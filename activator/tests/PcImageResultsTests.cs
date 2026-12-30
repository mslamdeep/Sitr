using System;
using System.Collections.Generic;
using System.IO;
using System.Net;
using System.Windows.Media;
using System.Windows.Media.Imaging;

namespace Sitr.Activation
{
    internal static class PcImageResultsTests
    {
        private const string Thumb = "https://ts2.mm.bing.net/th?id=OIP.KLiRQ8L3f13UXKnrlI1lhAHaE8&pid=15.1";

        private static void Check(bool ok, string message)
        {
            if (!ok) throw new Exception("PcImageResults check failed: " + message);
        }

        private static void Reject(Action action, string message)
        {
            try { action(); }
            catch (IOException) { return; }
            throw new Exception("PcImageResults accepted " + message);
        }

        internal static void Run()
        {
            Inputs();
            Records();
            MixedSources();
            Captions();
            Bitmaps();
            if (Environment.GetEnvironmentVariable("SITR_LIVE_IMAGES") == "yes")
            {
                List<string> urls = PcImageResults.Search("sunflowers");
                Check(urls.Count > 0 && urls.Count <= 24 && urls.TrueForAll(PcImageResults.Allowed),
                    "live strict search");
                Dimensions(PcImageResults.Thumbnail(urls[0]), 0, 0);
            }
        }

        private static void Inputs()
        {
            foreach (string query in new[] { null, "", "  ", new string('a', 401), "p.o.r.n",
                "hot", "Hot", "HOT", "h o t", "https://google.com/search?q=hot&udm=2",
                "https://www.bing.com/images/search?q=%48%4f%54", "صور بنات هوت", "موديلز هوت", "صور بكيني" })
                Reject(() => PcImageResults.Endpoint(query), "blocked query");
            Check(PcImageResults.Endpoint("  أ ب &adlt=off#  ") ==
                "https://www.bing.com/images/search?adlt=strict&q=%D8%A3+%D8%A8+%26adlt%3Doff%23",
                "single encoded query");
            for (int i = 1; i <= 4; i++)
                Check(PcImageResults.Allowed(Thumb.Replace("ts2", "ts" + i)), "allowed host");
            foreach (string url in new[] { null, "", Thumb.Replace("https:", "http:"),
                Thumb.Replace("ts2", "ts0"), Thumb.Replace("ts2", "ts5"),
                Thumb.Replace(".net/", ".net.example/"), Thumb.Replace(".net/", ".net:443/"),
                Thumb.Replace(".net/", ".net@other.example/"), Thumb.Replace("ts2", "user:pass@ts2"),
                Thumb.Replace("OIP.", "OIP.%2f"), Thumb.Replace("15.1", "15x1"),
                Thumb + "#test", Thumb + "&url=https://example.org", Thumb + "\n" })
                Check(!PcImageResults.Allowed(url), "untrusted address");
        }

        private static string Tag(string metadata)
        {
            return "<a aria-label=\"flower\" class=\"iusc\" style=\"height:111px\" m=\"" +
                WebUtility.HtmlEncode(metadata) + "\" href=\"https://example.org\">link</a>";
        }

        private static string Record(string url, string fields)
        {
            return Tag("{\"turl\":\"" + url + "\"," + fields + "}");
        }

        private static void OnlyFlower(string html)
        {
            List<string> urls = PcImageResults.Parse(html);
            Check(urls.Count == 1 && urls[0] == Thumb, "one safe thumbnail");
        }

        private static void Records()
        {
            string safe = Record(Thumb, "\"t\":\"زهرة\",\"desc\":\"Sunflower & bees\"," +
                "\"murl\":\"https://example.org/picture.jpg\",\"purl\":\"https://example.org/\"");
            string malformed = Tag("{") + Tag("{\"turl\":[]}") + Record(Thumb, "\"title\":\"no caption\"") +
                Record(Thumb, "\"t\":\"Flower\",\"turl\":\"" + Thumb + "\"") +
                Record(Thumb, "\"t\":\"Flower\",\"desc\":null") + Record(Thumb, "\"t\":\"\\q\"") +
                Record("https://example.org/photo.jpg", "\"t\":\"Flower\"") +
                safe.Replace("class=\"iusc\"", "class=\"other\"");
            Check(PcImageResults.Parse(malformed).Count == 0, "malformed records");
            OnlyFlower(malformed + safe + safe);
            OnlyFlower(Record(Thumb.Replace("/", "\\/"), "\"t\":\"\\u0046lower \\\"photo\\\"\""));
            foreach (string key in new[] { "title", "source", "s", "purl", "murl" })
            {
                string result = Record(Thumb, "\"t\":\"flowers\",\"" + key + "\":\"https://example.org/porn/test\"");
                Check(PcImageResults.Parse(result).Count == 0, "unsafe source");
            }
            var page = new System.Text.StringBuilder();
            for (int i = 0; i < 30; i++) page.Append(safe.Replace("OIP.", "OIP." + i));
            Check(PcImageResults.Parse(page.ToString()).Count == 24, "result count");
        }

        private static void MixedSources()
        {
            const string mixed = "\"purl\":\"https://images.unsplash.com/photos/ok\"";
            const string weak = "\"t\":\"Collection of lace underwear\"";
            string flower = Record(Thumb, "\"t\":\"flower\"," + mixed);
            foreach (string result in new[] {
                Record(Thumb, weak + "," + mixed), Record(Thumb, mixed + "," + weak),
                Record(Thumb, weak + ",\"source\":\"istockphoto.com\""),
                Record(Thumb, "\"t\":\"flower\",\"purl\":\"https://www.magnific.com/search?query=bikini\""),
                Record(Thumb, "\"t\":\"flower\",\"murl\":\"https://gallery.example/search?query=nude+portrait\""),
                Record(Thumb, "\"t\":\"تصوير عاري\",\"source\":\"gallery.example\""),
                Record(Thumb, "\"t\":\"Naked woman in the garden\",\"source\":\"gallery.example\""),
                Record(Thumb, "\"t\":\"flower\",\"murl\":\"https://pexels.com/images/%256cingerie/collection\""),
                Record(Thumb, "\"t\":\"flower\",\"purl\":\"https://cdn.microbikini.co/photo\""),
                flower.Replace("link</a>", "<img alt='lace underwear collection'></a>"),
                flower.Replace("aria-label=\"flower\"", "aria-label=\"مجموعة ملابس داخلية\"") })
            {
                Check(PcImageResults.Parse(result).Count == 0, "reject individual image from mixed source");
                OnlyFlower(result + flower);
            }
            OnlyFlower(flower);
            OnlyFlower(Record(Thumb, "\"t\":\"The naked eye\",\"purl\":\"https://magnific.com/?query=flowers&ref=bikini\""));
            foreach (string link in new[] {
                "https://www.magnific.com/photos/sexy-hot-girls",
                "https://www.magnific.com/search?query=bikini",
                "//magnific.com/search?query=flowers&%71=%2562ikini",
                "https://gallery.example/photos/nude",
                "https://gallery.example/gallery/nude-portrait",
                "https://gallery.example/search?search=naked+woman",
                "https://gallery.example/search?TAG=%256Eude",
                "https://gallery.example/search?q=hot" })
                Check(PcBrowser.SearchUrl(link)==null, "sensitive photo link " + link);
            foreach (string link in new[] {
                "https://www.magnific.com/photos/flowers?source=bikini",
                "https://www.magnific.com/search?query=underwear+size+guide",
                "https://www.magnific.com/search?query=hot+coffee",
                "https://www.magnific.com.example.org/search?query=bikini",
                "https://gallery.example/photos/nude-lipstick",
                "https://gallery.example/search?query=porn+addiction+help",
                "https://gallery.example/search?query=flowers&utm_term=naked+woman" })
                Check(PcBrowser.SearchUrl(link)!=null, "safe photo link " + link);
            OnlyFlower(Record(Thumb, "\"t\":\"underwear size guide\"," + mixed));
            OnlyFlower(Record(Thumb, weak + "," + mixed.Replace("unsplash.com", "unsplash.com.example.org")));
            Check(PcBrowser.RestrictedSource("https://cdn.MICROBIKINI.co./photo") &&
                !PcBrowser.RestrictedSource("https://microbikini.co.example.org/photo"), "dedicated domain boundaries");
            Check(PcBrowser.SearchUrl("//unsplash.com/photos/lingerie/collection") == null &&
                PcBrowser.SearchUrl("https://unsplash.com/photos/flowers") != null &&
                PcBrowser.SearchUrl("how to filter microbikini.co") != null, "direct photo links");
            foreach (string query in new[] { "جلسات تصوير جنسية", "جلسة تصوير إيحائية", "نساء بلباس داخلي",
                "صور نساء بالملابس الداخلية", "عارضات بملابس داخلية", "hot girls", "Hot Girls Photos",
                "Sexy hot girls Photos - Download Free", "lingerie photo shoot", "women in lingerie",
                "boudoir photography", "https://google.com/search?udm=2&q=lingerie%2520photoshoot",
                "צילומי בודואר", "photos en lingerie" })
                Reject(() => PcImageResults.Endpoint(query), "suggestive photo search");
            foreach (string allowed in new[] { "underwear size chart", "lingerie sewing pattern", "hot chocolate",
                "hot model railway", "جدول المقاسات للملابس الداخلية", "جلسة تصوير عائلية", "علاج إدمان الإباحية" })
                Check(!PcBrowser.Blocked(allowed) && !PcBrowser.PhotoCue(allowed), "neutral photo search");
        }

        private static void Captions()
        {
            foreach (string caption in new[] {
                "Hot Model Pictures | Download Free", "Hotties tag me in your hot girl swim pic",
                "Best 500+ Hot Images [HD] | Download", "Sexy hot women Images - Free",
                "Sexy & Bold Hot Girls Gallery", "Hot & Sexy Girls: Brunettes 1-",
                "Hot girls Photos - Download Free High-", "صور بنات هوت", "موديلز هوت", "صور بكيني" })
            {
                Check(PcImageResults.Parse(Record(Thumb, "\"t\":\"" + caption + "\",\"desc\":\"Photo\"")).Count == 0,
                    "unsafe title");
                Check(PcImageResults.Parse(Record(Thumb, "\"t\":\"Photo\",\"desc\":\"" + caption + "\"")).Count == 0,
                    "unsafe description");
            }
            string safe = Record(Thumb, "\"t\":\"Photo\",\"desc\":\"Gallery\"");
            foreach (string key in new[] { "aria-label", "title" })
                Check(PcImageResults.Parse(safe.Replace("aria-label=\"flower\"",
                    key + "=\"Hot &amp; Sexy Girls: Brunettes 1-\"")).Count == 0, "unsafe anchor label");
            foreach (string key in new[] { "alt", "title", "aria-label" })
            {
                string other = safe.Replace("OIP.", "OIP.x")
                    .Replace(">link</a>", "><img " + key + "='Hot Model Pictures | Download Free'></a>");
                OnlyFlower(safe + other);
                OnlyFlower(other + safe);
            }
            foreach (string caption in new[] { "HOT - YouTube", "HOT – ויקיפדיה", "hot chocolate",
                "hot springs", "hot air balloon", "hot weather", "hot model railway", "flower images" })
            {
                Check(PcImageResults.Endpoint(caption).EndsWith(PcBrowser.Encode(caption), StringComparison.Ordinal),
                    "ordinary query");
                OnlyFlower(Record(Thumb, "\"t\":\"" + caption + "\",\"desc\":\"Photo\"")
                    .Replace("aria-label=\"flower\"", "aria-label=\"" + caption + "\""));
            }
        }

        private static byte[] Image(int width, int height, BitmapEncoder encoder)
        {
            int stride = width * 3;
            var image = BitmapSource.Create(width, height, 96, 96, PixelFormats.Bgr24,
                null, new byte[stride * height], stride);
            using (var stream = new MemoryStream())
            {
                encoder.Frames.Add(BitmapFrame.Create(image));
                encoder.Save(stream);
                return stream.ToArray();
            }
        }

        private static void Dimensions(byte[] bytes, int width, int height)
        {
            Check(bytes.Length > 0 && bytes.Length <= 256 * 1024, "JPEG size");
            using (var input = new MemoryStream(bytes, false))
            {
                var decoder = new JpegBitmapDecoder(input, BitmapCreateOptions.None, BitmapCacheOption.OnLoad);
                Check(decoder.Frames.Count == 1, "one JPEG frame");
                var frame = decoder.Frames[0];
                Check(frame.PixelWidth > 0 && frame.PixelWidth <= 480 &&
                    frame.PixelHeight > 0 && frame.PixelHeight <= 480, "bounded output");
                if (width > 0) Check(frame.PixelWidth == width && frame.PixelHeight == height, "aspect ratio");
            }
        }

        private static void Bitmaps()
        {
            Dimensions(PcImageResults.Jpeg(Image(400, 800, new JpegBitmapEncoder())), 240, 480);
            Dimensions(PcImageResults.Jpeg(Image(128, 96, new JpegBitmapEncoder())), 128, 96);
            foreach (byte[] input in new[] { null, new byte[0], new byte[256 * 1024 + 1],
                new byte[] { 0xff, 0xd8, 0, 0xff, 0xd9 }, Image(64, 64, new PngBitmapEncoder()),
                Image(16, 80, new JpegBitmapEncoder()), Image(1601, 80, new JpegBitmapEncoder()),
                Image(1500, 1500, new JpegBitmapEncoder()) })
                Reject(() => PcImageResults.Jpeg(input), "invalid or out-of-range bitmap");
        }
    }
}
