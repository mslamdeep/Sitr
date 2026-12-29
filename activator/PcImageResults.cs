using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.IO;
using System.Net;
using System.Net.Cache;
using System.Runtime.InteropServices;
using System.Text;
using System.Text.RegularExpressions;
using System.Windows.Media;
using System.Windows.Media.Imaging;

namespace Sitr.Activation
{
    // Called only after an explicit search. Never follow source links or load originals.
    internal static class PcImageResults
    {
        private const string SearchPrefix = "https://www.bing.com/images/search?adlt=strict&q=";
        private const int MaxHtml = 1024 * 1024, MaxJpeg = 256 * 1024, Side = 480;
        private static readonly Regex Thumb = new Regex(
            @"\Ahttps://ts[1-4]\.mm\.bing\.net/th\?id=OIP\.[A-Za-z0-9_-]{12,100}&pid=15\.1\z");

        internal static List<string> Search(string query)
        {
            return Parse(Encoding.UTF8.GetString(Get(Endpoint(query), "text/html", MaxHtml)));
        }

        internal static string Endpoint(string input)
        {
            if (String.IsNullOrWhiteSpace(input) || input.Length > 400 || PcBrowser.Blocked(input))
                throw new IOException();
            return SearchPrefix + PcBrowser.Encode(input.Trim());
        }

        internal static byte[] Thumbnail(string url)
        {
            if (!Allowed(url)) throw new IOException();
            return Jpeg(Get(url, "image/jpeg", MaxJpeg));
        }

        internal static bool Allowed(string url)
        {
            return url != null && Thumb.IsMatch(url);
        }

        private static byte[] Get(string url, string mime, int limit)
        {
            var request = (HttpWebRequest)WebRequest.Create(url);
            request.AllowAutoRedirect = false;
            request.CachePolicy = new RequestCachePolicy(RequestCacheLevel.NoCacheNoStore);
            request.UseDefaultCredentials = false;
            request.Credentials = null;
            request.CookieContainer = null;
            request.Proxy = null;
            request.Timeout = 6000;
            request.ReadWriteTimeout = 5000;
            request.UserAgent = "Sitr/" + typeof(PcImageResults).Assembly.GetName().Version.ToString(3) + " (Windows; image search)";
            request.Accept = mime;
            request.Headers[HttpRequestHeader.AcceptEncoding] = "identity";
            var clock = Stopwatch.StartNew();
            try
            {
                using (var response = (HttpWebResponse)request.GetResponse())
                {
                    if (response.StatusCode != HttpStatusCode.OK || response.ContentLength > limit ||
                        !String.Equals(response.ContentType.Split(';')[0].Trim(), mime, StringComparison.OrdinalIgnoreCase) ||
                        (!String.IsNullOrEmpty(response.ContentEncoding) &&
                         !String.Equals(response.ContentEncoding, "identity", StringComparison.OrdinalIgnoreCase)))
                        throw new IOException();
                    using (var input = response.GetResponseStream())
                    using (var data = new MemoryStream())
                    {
                        byte[] buffer = new byte[8192];
                        while (true)
                        {
                            int count = input.Read(buffer, 0, buffer.Length);
                            if (clock.ElapsedMilliseconds > 12000 || data.Length + count > limit) throw new IOException();
                            if (count == 0) break;
                            data.Write(buffer, 0, count);
                        }
                        if (data.Length == 0 || (response.ContentLength >= 0 && response.ContentLength != data.Length))
                            throw new IOException();
                        return data.ToArray();
                    }
                }
            }
            catch (WebException error)
            {
                if (error.Response != null) error.Response.Close();
                // Do not propagate a transport message containing a user's query.
                throw new IOException();
            }
            catch (IOException) { throw new IOException(); }
        }

        internal static List<string> Parse(string html)
        {
            var urls = new List<string>();
            int offset = 0, candidates = 0;
            while (urls.Count < 24 && candidates < 96)
            {
                int start = html.IndexOf("<a ", offset, StringComparison.Ordinal);
                if (start < 0) break;
                int end = html.IndexOf('>', start + 3);
                if (end < 0) break;
                offset = end + 1;
                if (end - start > 16384) continue;
                string tag = html.Substring(start, end - start);
                if (!tag.Contains(" class=\"iusc\"")) continue;
                int m = tag.IndexOf(" m=\"", StringComparison.Ordinal);
                if (m < 0) continue;
                int close = tag.IndexOf('"', m + 4);
                if (close < 0) continue;
                candidates++;
                var check = new PhotoCheck();
                if (BlockedAttribute(tag, "aria-label", check) || BlockedAttribute(tag, "title", check) ||
                    BlockedImageLabel(html, offset, check)) continue;
                string json = WebUtility.HtmlDecode(tag.Substring(m + 4, close - m - 4));
                string url = Metadata(json, check);
                if (Allowed(url) && !urls.Contains(url)) urls.Add(url);
            }
            return urls;
        }

        // Only combine evidence belonging to this photo, regardless of field order.
        private sealed class PhotoCheck
        {
            private bool mixed, cue;

            internal bool Label(string text)
            {
                if (PcBrowser.Blocked(text)) return true;
                cue |= PcBrowser.PhotoCue(text);
                return mixed && cue;
            }

            internal bool Source(string text, bool required)
            {
                if (PcBrowser.Blocked(text)) return true;
                string path;
                PcBrowser.SourceKind kind = PcBrowser.ClassifySource(text.Trim(), out path);
                if (kind == PcBrowser.SourceKind.Block || (required && path == null)) return true;
                mixed |= kind == PcBrowser.SourceKind.Context;
                cue |= path==null ? PcBrowser.PhotoCue(text) : PcBrowser.PhotoSourceCue(path);
                return mixed && cue;
            }
        }

        private static bool BlockedImageLabel(string html, int offset, PhotoCheck check)
        {
            string card = html.Substring(offset, Math.Min(16384, html.Length - offset));
            int stop = card.IndexOf("</a>", StringComparison.Ordinal);
            if (stop < 0) stop = card.Length;
            int next = card.IndexOf("<a ", StringComparison.Ordinal);
            if (next >= 0) stop = Math.Min(stop, next);
            int start = card.IndexOf("<img ", StringComparison.Ordinal);
            if (start < 0 || start >= stop) return false;
            int end = card.IndexOf('>', start);
            if (end < 0 || end >= stop) return true;
            string img = card.Substring(start, end - start);
            return BlockedAttribute(img, "alt", check) || BlockedAttribute(img, "title", check) ||
                BlockedAttribute(img, "aria-label", check);
        }

        private static bool BlockedAttribute(string tag, string name, PhotoCheck check)
        {
            int index = tag.IndexOf(" " + name + "=", StringComparison.Ordinal);
            if (index < 0) return false;
            int start = index + name.Length + 2;
            if (start >= tag.Length || (tag[start] != '"' && tag[start] != '\'')) return true;
            int end = tag.IndexOf(tag[start], start + 1);
            return end < 0 || check.Label(WebUtility.HtmlDecode(tag.Substring(start + 1, end - start - 1)));
        }

        // A bounded, flat JSON object of strings. Anchor every pair at the current position.
        // Keep duplicate keys visible and accept only JSON escapes before unescaping them.
        private const string JsonString = @"""((?>[^""\\\x00-\x1f]+|\\(?:[""\\/bfnrt]|u[0-9a-fA-F]{4}))*)""";
        private static readonly Regex Pair = new Regex(
            @"\G\s*" + JsonString + @"\s*:\s*" + JsonString + @"\s*([,}])");

        private static string Metadata(string json, PhotoCheck check)
        {
            json = json.Trim();
            if (json.Length < 2 || json[0] != '{') return null;
            string url = null;
            bool caption = false;
            int offset = 1;
            while (offset < json.Length)
            {
                Match pair = Pair.Match(json, offset);
                if (!pair.Success) return null;
                offset += pair.Length;
                string key = Regex.Unescape(pair.Groups[1].Value);
                string value = Regex.Unescape(pair.Groups[2].Value);
                switch (key)
                {
                    case "turl":
                        if (url != null) return null;
                        url = value;
                        break;
                    case "source": case "s": case "purl": case "murl":
                        if (check.Source(value, key == "purl" || key == "murl")) return null;
                        break;
                    case "t": case "desc": case "title":
                        if (check.Label(value)) return null;
                        if ((key == "t" || key == "desc") && !String.IsNullOrWhiteSpace(value)) caption = true;
                        break;
                }
                if (pair.Groups[3].Value == "}") return caption && offset == json.Length ? url : null;
            }
            return null;
        }

        internal static byte[] Jpeg(byte[] bytes)
        {
            if (bytes == null || bytes.Length < 4 || bytes.Length > MaxJpeg ||
                bytes[0] != 0xff || bytes[1] != 0xd8 ||
                bytes[bytes.Length - 2] != 0xff || bytes[bytes.Length - 1] != 0xd9)
                throw new IOException();
            try
            {
                using (var input = new MemoryStream(bytes, false))
                using (var output = new MemoryStream())
                {
                    // Read dimensions from the decoder before loading any pixel buffer.
                    var decoder = new JpegBitmapDecoder(input, BitmapCreateOptions.DelayCreation |
                        BitmapCreateOptions.IgnoreColorProfile, BitmapCacheOption.None);
                    if (decoder.Frames.Count != 1) throw new IOException();
                    BitmapSource source = decoder.Frames[0];
                    int w = source.PixelWidth, h = source.PixelHeight;
                    if (w < 32 || h < 32 || w > 1600 || h > 1600 || w * h > 2000000)
                        throw new IOException();
                    int largest = Math.Max(w, h);
                    if (largest > Side)
                    {
                        double scale = (double)Side / largest;
                        source = new TransformedBitmap(source, new ScaleTransform(scale, scale));
                    }
                    source = new FormatConvertedBitmap(source, PixelFormats.Bgr24, null, 0);
                    w = source.PixelWidth;
                    h = source.PixelHeight;
                    if (w <= 0 || h <= 0 || w > Side || h > Side) throw new IOException();
                    // Copy only pixels so the encoded frame cannot retain source metadata.
                    int stride = w * 3;
                    var pixels = new byte[stride * h];
                    source.CopyPixels(pixels, stride, 0);
                    var clean = BitmapSource.Create(w, h, 96, 96, PixelFormats.Bgr24, null, pixels, stride);
                    var encoder = new JpegBitmapEncoder { QualityLevel = 85 };
                    encoder.Frames.Add(BitmapFrame.Create(clean));
                    encoder.Save(output);
                    if (output.Length == 0 || output.Length > MaxJpeg) throw new IOException();
                    return output.ToArray();
                }
            }
            catch (FileFormatException) { throw new IOException(); }
            catch (NotSupportedException) { throw new IOException(); }
            catch (ArgumentException) { throw new IOException(); }
            catch (COMException) { throw new IOException(); }
        }
    }
}
