using System;
using System.Collections.Generic;
using System.Globalization;
using System.IO;
using System.IO.Compression;
using System.Reflection;
using System.Text;
using System.Text.RegularExpressions;

namespace Sitr.Activation
{
    internal sealed class PcRule
    {
        internal string Browser;
        internal string Path;
        internal string Name;
        internal object Value;
        internal string Previous;
        internal string PreviousDirect;
    }

    // Desired HKLM policy values only. Reading, applying and restoring them belongs to the caller.
    internal static class PcBrowser
    {
        private const int Limit = 1000;
        internal const string TestTerm="sitr-word-check-731";
        internal const string TestUrl="https://www.google.com/search?udm=2&q="+TestTerm;
        // No path restriction. The same q parameter is used on /search, /images,
        // /imgres and /images/search. Match only these hosts and their subdomains.
        private static readonly string[] Prefixes = {
            "google.com?q=", "bing.com?q=", "google.co.il?q="
        };

        internal static List<PcRule> Rules()
        {
            var urls = Patterns();
            var previous = urls.ConvertAll(value => value.Replace("?q=", "/search?q="));
            // Keep one neutral search for a user-initiated, end-to-end browser check.
            urls[Limit-1]="google.com?q="+TestTerm;
            var direct=new List<string>(urls);
            // Keep the historical slot values above for conditional upgrades.
            // The first 960 entries and the last ten remain stable.
            int slot=Limit-1-3*Prefixes.Length;
            foreach(string token in new[]{"hot","Hot","HOT"})
                foreach(string prefix in Prefixes)urls[slot++]=prefix+token;
            // Reuse only selected case variants. Keep all lowercase terms on
            // every engine and scope mixed sites to specific photo searches.
            var photoRules=new Queue<string>();
            foreach(string term in new[]{"hot girl","Hot Girls","HOT GIRLS","hot girls photos",
                "lingerie photoshoot","women in lingerie","نساء بملابس داخلية","جلسات تصوير مثيرة","بنات بلباس داخلي"})
                photoRules.Enqueue(Prefixes[0]+Encode(term));
            photoRules.Enqueue(Prefixes[0]+"hot%20girls");
            photoRules.Enqueue("unsplash.com/s/photos/hot-girl");
            photoRules.Enqueue("pexels.com/search/hot%20girl");
            foreach(string token in new[]{"XXX","Xxx","Sex","SEXY","Sexy"})
                foreach(string prefix in Prefixes) {
                    if(prefix==Prefixes[0] && (token=="XXX" || token=="SEXY" || token=="Sexy"))continue;
                    urls[direct.IndexOf(prefix+token)]=photoRules.Dequeue();
                }
            var result = new List<PcRule>(3 * urls.Count + 10);
            AddBrowser(result, "Chrome", @"SOFTWARE\Policies\Google\Chrome", urls,previous,direct);
            AddBrowser(result, "Edge", @"SOFTWARE\Policies\Microsoft\Edge", urls,previous,direct);
            AddBrowser(result, "Brave", @"SOFTWARE\Policies\BraveSoftware\Brave", urls,null,direct);
            return result;
        }

        private static void AddBrowser(List<PcRule> rules, string browser, string path, List<string> urls,List<string> previous,List<string> direct)
        {
            rules.Add(new PcRule { Browser=browser, Path=path, Name="ForceGoogleSafeSearch", Value=1 });
            if (browser == "Edge")
                rules.Add(new PcRule { Browser=browser, Path=path, Name="ForceBingSafeSearch", Value=2 });
            rules.Add(new PcRule { Browser=browser, Path=path, Name="ForceYouTubeRestrict", Value=1 });
            rules.Add(new PcRule { Browser=browser, Path=path, Name="DnsOverHttpsMode", Value="off" });
            string blockPath = path + @"\URLBlocklist";
            for (int i = 0; i < urls.Count; i++)
                rules.Add(new PcRule { Browser=browser, Path=blockPath,
                    Name=(i + 1).ToString(CultureInfo.InvariantCulture), Value=urls[i],
                    Previous=previous == null ? null : previous[i],
                    PreviousDirect=direct[i]==urls[i]?null:direct[i] });
        }

        // Match Android's URLEncoder with '*' escaped as well. Neither a wildcard nor
        // an extra query field may be introduced by a term in the shared dictionary.
        internal static string Encode(string term)
        {
            var text = new StringBuilder();
            foreach (byte b in Encoding.UTF8.GetBytes(term))
            {
                if ((b >= 'a' && b <= 'z') || (b >= 'A' && b <= 'Z') ||
                    (b >= '0' && b <= '9') || b == '-' || b == '_' || b == '.')
                    text.Append((char)b);
                else if (b == ' ') text.Append('+');
                else text.Append('%').Append(b.ToString("X2", CultureInfo.InvariantCulture));
            }
            return text.ToString();
        }

        // The local search box checks the query before constructing a URL. It does
        // not inspect browser activity or change any system or browser settings.
        internal static string SearchUrl(string input)
        {
            if (String.IsNullOrWhiteSpace(input) || input.Length > 400 || Blocked(input)) return null;
            return "https://www.google.com/search?safe=active&q=" + Encode(input.Trim());
        }

        internal static bool Blocked(string input)
        {
            if (String.IsNullOrEmpty(input)) return false;
            if (input.Length > 4096) return true;
            try
            {
                input=input.Trim();
                string path;
                SourceKind source = ClassifySource(input, out path);
                if(source == SourceKind.Block || (source == SourceKind.Context && PhotoCue(path)))return true;
                // A pasted query may already be encoded. Decode only for matching.
                // The destination always receives the user's text as one literal q value.
                for (int depth = 0; depth <= 2; depth++)
                {
                    var url=SearchAddress.Match(input);
                    if (url.Success)
                    {
                        bool found=false;
                        foreach (string entry in url.Groups[1].Value.Split('&'))
                        {
                            int i=entry.IndexOf('=');
                            if(i<1 || !String.Equals(Decode(entry.Substring(0,i)),"q",StringComparison.OrdinalIgnoreCase))continue;
                            found=true;
                            if(Matches(Decode(Decode(entry.Substring(i+1)))))return true;
                        }
                        if(found)return false;
                    }
                    if (depth == 2 || !input.Contains("%")) break;
                    string decoded = Decode(input);
                    if (decoded == input) break;
                    input = decoded;
                }
                return Matches(input);
            }
            catch (ArgumentException) { return true; } // Malformed Unicode.
            catch (UriFormatException) { return true; }
        }

        // The same curated list is shipped in the signed phone app. Match the
        // source hostname only. A mention in a query or a path is not a DNS match.
        private static readonly Lazy<HashSet<string>> ImageHosts=new Lazy<HashSet<string>>(ReadImageHosts);

        private static HashSet<string> ReadImageHosts()
        {
            var set=new HashSet<string>(StringComparer.OrdinalIgnoreCase);
            using(var source=typeof(PcBrowser).Assembly.GetManifestResourceStream("Sitr.apk"))
            using(var zip=new ZipArchive(source,ZipArchiveMode.Read))
            {
                var entry=zip.GetEntry("assets/vision/blocked.hosts");
                if(entry==null || entry.Length>4*1024*1024)throw new InvalidDataException("قائمة مصادر الصور غير متاحة.");
                using(var reader=new StreamReader(entry.Open(),new UTF8Encoding(false,true)))
                {
                    string row;
                    while((row=reader.ReadLine())!=null)
                    {
                        if(row.Length==0 || row[0]=='#')continue;
                        if(row.Length>253 || !set.Add(row))throw new InvalidDataException("قائمة مصادر الصور غير صالحة.");
                    }
                }
            }
            if(set.Count==0)throw new InvalidDataException("قائمة مصادر الصور فارغة.");
            return set;
        }

        internal enum SourceKind { Other, Context, Block }
        private static readonly Lazy<Dictionary<string,SourceKind>> PhotoSites =
            new Lazy<Dictionary<string,SourceKind>>(ReadPhotoSites);

        private static Dictionary<string,SourceKind> ReadPhotoSites()
        {
            const string label = @"[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?";
            var rule = new Regex(@"\A(block|context) (" + label + @"(?:\." + label + @")+)\z");
            var sites = new Dictionary<string,SourceKind>(StringComparer.OrdinalIgnoreCase);
            using (var input = typeof(PcBrowser).Assembly.GetManifestResourceStream("Sitr.sites"))
            using (var reader = new StreamReader(input, new UTF8Encoding(false,true)))
            {
                string line;
                while ((line = reader.ReadLine()) != null)
                {
                    if (line.Length == 0 || line[0] == '#') continue;
                    Match match = rule.Match(line);
                    string host = match.Groups[2].Value;
                    if (!match.Success || host.Length > 253 || sites.ContainsKey(host))
                        throw new InvalidDataException("قاعدة مصدر صور غير صالحة.");
                    sites.Add(host, match.Groups[1].Value == "block" ? SourceKind.Block : SourceKind.Context);
                }
            }
            if (sites.Count == 0) throw new InvalidDataException("قائمة مصادر الصور فارغة.");
            return sites;
        }

        internal static bool RestrictedSource(string text)
        {
            string path;
            return ClassifySource(text, out path) == SourceKind.Block;
        }

        internal static SourceKind ClassifySource(string text, out string path)
        {
            path = null;
            if (String.IsNullOrEmpty(text) || text.Length>4096 || text.IndexOf('.')<1) return SourceKind.Other;
            Uri source;
            if(!text.StartsWith("https://",StringComparison.OrdinalIgnoreCase) &&
               !text.StartsWith("http://",StringComparison.OrdinalIgnoreCase))
            {
                if(text.StartsWith("//",StringComparison.Ordinal))text="https:"+text;
                else if(text.IndexOfAny(new[]{' ','\n','\t','\r',':'})<0)text="https://"+text;
                else return SourceKind.Other;
            }
            if(!Uri.TryCreate(text,UriKind.Absolute,out source) || source.HostNameType!=UriHostNameType.Dns)return SourceKind.Other;
            path = source.AbsolutePath;
            string host=source.IdnHost.TrimEnd('.');
            SourceKind kind = SourceKind.Other;
            int start=0;
            while(start<host.Length) {
                string suffix = host.Substring(start);
                if(ImageHosts.Value.Contains(suffix))return SourceKind.Block;
                if(kind == SourceKind.Other) PhotoSites.Value.TryGetValue(suffix, out kind);
                int dot=host.IndexOf('.',start);
                if(dot<0)break;
                start=dot+1;
            }
            return kind;
        }

        internal static bool PhotoCue(string value)
        {
            if (String.IsNullOrEmpty(value)) return false;
            if (value.Length > 4096) return true;
            try { return SearchWords.PhotoCue(" " + NormalizeQuery(Decode(Decode(value))) + " "); }
            catch (ArgumentException) { return true; }
            catch (UriFormatException) { return true; }
        }

        private static readonly System.Text.RegularExpressions.Regex SearchAddress =
            new System.Text.RegularExpressions.Regex(
                @"\A(?:https?://)?(?:(?:www|images|m)\.)?(?:google\.(?:(?:co|com)\.)?[a-z]{2,3}|bing\.com)(?:/[^?#\s]*)?[?#]([^#]*)",
                System.Text.RegularExpressions.RegexOptions.IgnoreCase | System.Text.RegularExpressions.RegexOptions.CultureInvariant);
        private static string Decode(string text) { return Uri.UnescapeDataString(text.Replace('+',' ')); }
        private static readonly System.Text.RegularExpressions.Regex Markup =
            new System.Text.RegularExpressions.Regex(@"&(?:amp|#0*38|#x0*26);",
                System.Text.RegularExpressions.RegexOptions.IgnoreCase | System.Text.RegularExpressions.RegexOptions.CultureInvariant);
        private static bool Matches(string query)
        {
            string normalized=NormalizeQuery(query.IndexOf('&')<0?query:Markup.Replace(query," "));
            return normalized.Length!=0 && !SearchWords.Help.Contains(normalized) && SearchWords.Match(normalized);
        }

        // Keep normalization and whole-token matching in sync with Android SearchTerms.
        private static string NormalizeQuery(string text)
        {
            string folded = text.Normalize(NormalizationForm.FormKD).ToLowerInvariant();
            var output = new StringBuilder(folded.Length);
            bool space = false;
            for (int i = 0; i < folded.Length; )
            {
                int start = i;
                int c = Char.ConvertToUtf32(folded, i);
                i += c > 0xffff ? 2 : 1;
                UnicodeCategory type = CharUnicodeInfo.GetUnicodeCategory(folded, start);
                if (type == UnicodeCategory.Format || c == 0x0640) continue;
                bool mark = type == UnicodeCategory.NonSpacingMark || type == UnicodeCategory.SpacingCombiningMark
                    || type == UnicodeCategory.EnclosingMark;
                if (mark && (c < 0x0900 || c > 0x097f)) continue;
                if (!mark && !Char.IsLetterOrDigit(folded, start))
                {
                    space = output.Length != 0;
                    continue;
                }
                if (space) output.Append(' ');
                space = false;
                if (c == 'ى' || c == 'ی') output.Append('ي');
                else if (c == 'ک') output.Append('ك');
                else if (c == 'ة') output.Append('ه');
                else if (type == UnicodeCategory.DecimalDigitNumber)
                    output.Append((char)('0' + CharUnicodeInfo.GetDecimalDigitValue(folded, start)));
                else output.Append(folded, start, i - start);
            }
            return output.ToString();
        }

        private static class SearchWords
        {
            // The resource contains PHRASES followed by EXACT in Android source order.
            private const int PhraseCount = 308;
            private const int ExactCount = 12;
            private static readonly HashSet<string> Phrases = new HashSet<string>(StringComparer.Ordinal);
            private static readonly HashSet<string> Exact = new HashSet<string>(StringComparer.Ordinal);
            private static readonly HashSet<string> Context = new HashSet<string>(StringComparer.Ordinal);
            private static readonly HashSet<string> Neutral = new HashSet<string>(StringComparer.Ordinal);
            internal static readonly HashSet<string> Help = new HashSet<string>(StringComparer.Ordinal);
            private static readonly int Longest;

            static SearchWords()
            {
                using (var input = Assembly.GetExecutingAssembly().GetManifestResourceStream("Sitr.terms"))
                {
                    if (input == null) throw new InvalidOperationException(I18n.T("قائمة البحث مفقودة من مساعد سِتر."));
                    using (var reader = new StreamReader(input, new UTF8Encoding(false, true), false))
                    {
                        for (int i = 0; i < PhraseCount + ExactCount; i++)
                        {
                            string line = reader.ReadLine();
                            if (String.IsNullOrWhiteSpace(line)) throw new InvalidDataException("قائمة البحث ناقصة.");
                            string key = String.Concat(Tokens(NormalizeQuery(line)));
                            if (i < PhraseCount)
                            {
                                Phrases.Add(key);
                                Longest = Math.Max(Longest, key.Length);
                            }
                            else Exact.Add(key);
                        }
                        if (reader.ReadLine() != "@PHOTO_EXACT") throw new InvalidDataException("قائمة فحص الصور ناقصة.");
                        string term;
                        string section = "@PHOTO_EXACT";
                        while ((term=reader.ReadLine())!=null)
                        {
                            if (term.StartsWith("@", StringComparison.Ordinal))
                            {
                                if ((section == "@PHOTO_EXACT" && term == "@PHOTO_PHRASES") ||
                                    (section == "@PHOTO_PHRASES" && term == "@PHOTO_CONTEXT") ||
                                    (section == "@PHOTO_CONTEXT" && term == "@PHOTO_NEUTRAL"))
                                { section = term; continue; }
                                throw new InvalidDataException("ترتيب قائمة فحص الصور غير صالح.");
                            }
                            string normalized = NormalizeQuery(term);
                            if (normalized.Length==0)throw new InvalidDataException("عبارة بحث فارغة.");
                            if (section == "@PHOTO_CONTEXT") Context.Add(" " + normalized + " ");
                            else if (section == "@PHOTO_NEUTRAL") Neutral.Add(" " + normalized + " ");
                            else
                            {
                                string key = String.Concat(Tokens(normalized));
                                if (section == "@PHOTO_EXACT") Exact.Add(key);
                                else { Phrases.Add(key); Longest = Math.Max(Longest,key.Length); }
                            }
                        }
                        if(Context.Count==0 || Neutral.Count==0 || !Exact.Contains("hot") || !Phrases.Contains("hotimages"))
                            throw new InvalidDataException("قائمة فحص الصور ناقصة.");
                    }
                }
                // Help exceptions apply only to the entire query.
                foreach (string help in new[] {
                    "علاج إدمان الإباحية", "علاج إدمان المواقع الإباحية", "أضرار الإباحية", "أضرار المواقع الإباحية",
                    "كيف أتخلص من إدمان الإباحية", "التخلص من إدمان الإباحية", "الإقلاع عن الإباحية",
                    "حجب الإباحية", "حجب المواقع الإباحية", "كيفية حجب المواقع الإباحية", "كيف أحجب المواقع الإباحية",
                    "porn addiction", "porn addiction help", "porn addiction treatment", "pornography addiction",
                    "quit porn", "how to quit porn", "block porn", "how to block porn", "porn blocker",
                    "גמילה מפורנו", "חסימת פורנו", "ترک اعتیاد به پورن"
                }) Help.Add(NormalizeQuery(help));
            }

            private static string[] Tokens(string normalized)
            {
                string[] parts = normalized.Split(' ');
                for (int i = 0; i < parts.Length; i++)
                {
                    string word = parts[i];
                    if (word.Length >= 6 && word.StartsWith("وال", StringComparison.Ordinal)) parts[i] = word.Substring(3);
                    else if (word.Length >= 5 && word.StartsWith("ال", StringComparison.Ordinal)) parts[i] = word.Substring(2);
                }
                return parts;
            }

            internal static bool PhotoCue(string text)
            {
                foreach (string word in Neutral) if (text.Contains(word)) return false;
                foreach (string word in Context) if (text.Contains(word)) return true;
                return false;
            }

            internal static bool Match(string normalized)
            {
                string[] tokens = Tokens(normalized);
                if (Exact.Contains(String.Concat(tokens))) return true;
                var key = new StringBuilder(Longest);
                for (int start = 0; start < tokens.Length; start++)
                {
                    key.Clear();
                    for (int end = start; end < tokens.Length; end++)
                    {
                        if (tokens[end].Length > Longest - key.Length) break;
                        key.Append(tokens[end]);
                        if (Phrases.Contains(key.ToString())) return true;
                    }
                }
                return false;
            }
        }

        private static List<string> Patterns()
        {
            var values = new List<string>();
            var seen = new HashSet<string>(StringComparer.Ordinal);
            using (var stream = Assembly.GetExecutingAssembly().GetManifestResourceStream("Sitr.terms"))
            {
                if (stream == null) throw new InvalidOperationException(I18n.T("قائمة البحث مفقودة من مساعد سِتر."));
                using (var reader = new StreamReader(stream, new UTF8Encoding(false, true), false))
                {
                    string line;
                    while ((line = reader.ReadLine()) != null)
                    {
                        if (line == "@PHOTO_EXACT") break;
                        string term = line.Trim();
                        if (term.Length == 0) continue;
                        string encoded = Encode(term);
                        if (seen.Add(encoded)) values.Add(encoded);
                    }
                }
            }
            if (values.Count != 320)
                throw new InvalidOperationException(I18n.T("عدد عبارات البحث غير صالح. لم تُجهّز سياسات المتصفّح."));

            // Each literal gets three rules before
            // spending any remaining slots on case variants or alternate space encoding.
            var urls = new List<string>(Limit);
            foreach (string value in values) AddQuery(urls, value);
            foreach (string word in new[] { "porn", "porno", "xxx", "sex", "sexy" })
            {
                if (!seen.Contains(word)) continue;
                string upper = word.ToUpperInvariant();
                if (seen.Add(upper)) AddQuery(urls, upper);
                string title = Char.ToUpperInvariant(word[0]) + word.Substring(1);
                if (seen.Add(title)) AddQuery(urls, title);
            }
            foreach (string value in values)
            {
                if (urls.Count == Limit) break;
                if (value.Contains("+")) AddQuery(urls, value.Replace("+", "%20"));
            }
            return urls;
        }

        private static void AddQuery(List<string> urls, string value)
        {
            foreach (string prefix in Prefixes)
            {
                if (urls.Count == Limit) return;
                urls.Add(prefix + value);
            }
        }
    }
}
