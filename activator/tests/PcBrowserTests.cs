using System;
using System.Collections.Generic;
using System.Globalization;
using System.IO;
using System.Reflection;
using System.Text;

namespace Sitr.Activation
{
    internal static class PcBrowserTests
    {
        private static void Check(bool ok, string message)
        {
            if (!ok) throw new Exception("PcBrowser check failed: " + message);
        }

        internal static void Run()
        {
            Check(PcBrowser.Encode("\u0623 \u05D0+&*=#?") == "%D8%A3+%D7%90%2B%26%2A%3D%23%3F",
                "UTF-8 and escaped query operators");
            Check(PcBrowser.Encode("A.b_2-~") == "A.b_2-%7E", "Android form encoding");

            var terms = new List<string>();
            using (var input = Assembly.GetExecutingAssembly().GetManifestResourceStream("Sitr.terms"))
            {
                Check(input != null, "embedded terms");
                using (var reader = new StreamReader(input, new UTF8Encoding(false, true), false))
                {
                    string term;
                    while ((term = reader.ReadLine()) != null)
                    {
                        if(term=="@PHOTO_EXACT")break;
                        Check(term.Length > 0 && term == term.Trim() && term[0] != '\uFEFF', "one phrase per line");
                        terms.Add(term);
                    }
                }
            }
            Check(terms.Count == 320 && new HashSet<string>(terms, StringComparer.Ordinal).Count == 320,
                "complete distinct dictionary");
            LocalSearch(terms);

            var rules = PcBrowser.Rules();
            Check(rules.Count == 3010, "three lists and ten browser settings");
            var chrome = ReadBrowser(rules, "Chrome", @"SOFTWARE\Policies\Google\Chrome");
            var edge = ReadBrowser(rules, "Edge", @"SOFTWARE\Policies\Microsoft\Edge");
            var brave = ReadBrowser(rules, "Brave", @"SOFTWARE\Policies\BraveSoftware\Brave");
            for (int i = 0; i < chrome.Length; i++)
                Check(chrome[i] == edge[i] && chrome[i] == brave[i], "consistent rule numbers");
            var unique = new HashSet<string>(chrome, StringComparer.Ordinal);
            Check(unique.Count == 1000, "no duplicates");
            Check(unique.Contains("google.com?q="+PcBrowser.TestTerm), "direct neutral image search control");
            var testUrl=new Uri(PcBrowser.TestUrl);
            Check(testUrl.GetLeftPart(UriPartial.Path)=="https://www.google.com/search" &&
                testUrl.Query=="?udm=2&q="+PcBrowser.TestTerm && testUrl.Fragment.Length==0 &&
                PcBrowser.TestTerm=="sitr-word-check-731" && !terms.Contains(PcBrowser.TestTerm),
                "open a fixed harmless browser test without any user query or private data");
            foreach(string term in terms)
                Check(unique.Contains("*?q="+PcBrowser.Encode(term)), "exact dictionary across hosts");
            foreach(string term in new[]{"PORNO","Porno","PORN","Porn","SEX","hot","Hot","HOT","سكس"})
                Check(unique.Contains("*?q="+PcBrowser.Encode(term)), "common case variants on all sites");
            Check(!unique.Contains("*?q=hot+weather") && !unique.Contains("*?q=hotel") &&
                !unique.Contains("*?q=porn+addiction"),"ordinary searches and help");
            foreach (string query in new[]{"XXX","Sexy","SEXY","hot girl","Hot Girls","HOT GIRLS","hot girls photos",
                "lingerie photoshoot","women in lingerie","نساء بملابس داخلية","جلسات تصوير مثيرة","بنات بلباس داخلي"})
                Check(unique.Contains("*?q="+PcBrowser.Encode(query)), "photo query and common case coverage");
            Check(unique.Contains("*?q=hot%20girls") && unique.Contains("*?query=sexy+hot+girls") &&
                unique.Contains("*?query=sexy%20hot%20girls") && unique.Contains("*?search=nude") &&
                unique.Contains("*/s/photos/hot-girl") && unique.Contains("*/search/hot%20girl") &&
                !unique.Contains("*") && !unique.Contains("*/photos/"), "narrow image searches only");
            foreach(string term in new[]{"porno","nude","hot girls","hot girl","sexy hot girls","hot women","عري","صور عارية"}) {
                string form="*?term="+PcBrowser.Encode(term);
                Check(unique.Contains(form) && unique.Contains(form.Replace("+","%20")),
                    "internal search term must cover both space encodings");
            }
            foreach(string term in new[]{"flowers","hot coffee","hot weather","hotel","porn addiction help"}) {
                string form="*?term="+PcBrowser.Encode(term);
                Check(!unique.Contains(form) && !unique.Contains(form.Replace("+","%20")) &&
                      !unique.Contains("*?term=hot*"),"neutral internal search blocked");
            }
            foreach(var url in new[] { "https://www.magnific.com/photos/sexy-hot-girls",
                    "https://example.org/photos/sexy-hot-girls?page=2","https://another.example/tag/nudity",
                    "https://www.example.org/images/nude-portraits" })
                Check(PathBlocked(chrome,url), "cross-site photo path must match");
            foreach(var url in new[] {"https://www.magnific.com/photos/flowers","https://example.org/photos/hot-coffee",
                    "https://example.org/search/porn-addiction-help","https://example.org/images/essex",
                    "https://example.com/category/sex-education","https://example.org/search/hotel"})
                Check(!PathBlocked(chrome,url), "neutral path blocked");
            Check(rules.FindAll(rule=>rule.PreviousDirect!=null).Count==63,"historical rule slots can be migrated");
            Upgrade120(chrome);
            PublishedUpgrade(chrome);
        }

        private static void Upgrade120(string[] current)
        {
            // Reconstruct the exact released 1.18–1.20 journal. The old and new
            // lists have equal sizes and share the neutral check at slot 1000.
            var released=(string[])current.Clone();
            int next=977;
            foreach(string term in new[]{"nudes","naked","nudity","sexy","nsfw","erotic","xxx"})
                foreach(string key in new[]{"s","text","keyword"}) released[next++]="*?"+key+"="+term;
            released[next++]="*?s=hot";
            Check(next==999,"unexpected prior browser list length");
            var journal=new Dictionary<string,object>(StringComparer.OrdinalIgnoreCase);
            foreach(string name in new[]{"Chrome","Edge","Brave"})
                for(int i=0;i<released.Length;i++)
                    journal.Add(name+".Url."+(i+1).ToString(CultureInfo.InvariantCulture),released[i]);
            var rules=PcBrowser.Rules(journal);
            int migrated=0;
            foreach(var rule in rules) {
                if(rule.PreviousPhoto==null)continue;
                int i=Int32.Parse(rule.Name,CultureInfo.InvariantCulture)-1;
                if(released[i]==current[i])continue;
                Check(rule.Previous==released[i] && (string)rule.Value==current[i],"previous owned entry");
                migrated++;
            }
            Check(migrated==3*22,"upgrade all changed terms in all owned browsers");
            journal["Chrome.Url.1000"]="other.example";
            journal.Remove("Brave.Url.1");
            foreach(var rule in PcBrowser.Rules(journal))
                if(rule.Name=="978")
                    Check((rule.Previous==released[977])==(rule.Browser=="Edge"),
                        "never adopt changed or incomplete historical policies");
        }

        private static void PublishedUpgrade(string[] installed)
        {
            // Simulate a future update without modifying the embedded release or HKLM.
            var journal=new Dictionary<string,object>(StringComparer.OrdinalIgnoreCase);
            foreach(string name in new[]{"Chrome","Edge","Brave"})
                for(int i=0;i<installed.Length;i++)
                    journal.Add(name+".Url."+(i+1).ToString(CultureInfo.InvariantCulture),installed[i]);
            var future=PcBrowser.Rules();
            foreach(var rule in future)
                if(rule.Name=="969")rule.Value="*?q=sitr-test-next-list";
            PcBrowser.MatchPublishedJournal(future,journal);
            Check(future.FindAll(r=>r.Previous==installed[968]).Count==3,
                "the released browser list upgrades all three owned policies");
            Check(future.FindAll(r=>r.Previous==installed[967]).Count==0,
                "leave unchanged entries alone");

            // One foreign or incomplete claim must invalidate that browser alone,
            // including when it is not the slot that is about to change.
            journal["Chrome.Url.2"]="other.example";
            journal.Remove("Brave.Url.3");
            var mixed=PcBrowser.Rules();
            foreach(var rule in mixed)
                if(rule.Name=="969")rule.Value="*?q=sitr-test-next-list";
            PcBrowser.MatchPublishedJournal(mixed,journal);
            foreach(var rule in mixed)
                if(rule.Name=="969")
                    Check((rule.Previous==installed[968])==(rule.Browser=="Edge"),
                        "only the browser with a complete published journal can migrate");
        }

        private static bool PathBlocked(string[] rules,string url)
        {
            var path=new Uri(url).AbsolutePath;
            return Array.Exists(rules, rule=>rule.StartsWith("*/",StringComparison.Ordinal)
                && path.StartsWith(rule.Substring(1),StringComparison.Ordinal));
        }

        private static void LocalSearch(List<string> terms)
        {
            Check(terms[308] == "sex" && terms[319] == "عاريات", "shared dictionary boundary");
            Check(PcBrowser.RestrictedSource("https://sub.PornHub.com./photo") &&
                  PcBrowser.RestrictedSource("https://example.org@xvideos.com/page") &&
                  !PcBrowser.RestrictedSource("https://notpornhub.com.example.org/") &&
                  !PcBrowser.RestrictedSource("https://example.org/?next=xvideos.com") &&
                  !PcBrowser.RestrictedSource("https://www.google.com/search?q=flowers") &&
                  !PcBrowser.RestrictedSource("https://www.instagram.com/p/abc"),"image host label boundaries");
            foreach (string term in terms)
                Check(PcBrowser.Blocked(term) && PcBrowser.SearchUrl(term) == null, "dictionary entry skipped");
            foreach (string input in new[] {
                "porno", "FREE PoRnO pics", "p.o.r.n.o", "p o r n", "p\u202Eo\u200Brn", "ＰＯＲＮＯ",
                "hot","Hot","HOT","H.O.T","Hot Model Pictures | Download Free",
                "Hotties tag me in your hot girl swim pic","Best 500+ Hot Images [HD] | Download",
                "Sexy hot women Images - Free","Sexy &amp; Bold Hot Girls Gallery",
                "Hot &amp; Sexy Girls: Brunettes 1-","Hot girls Photos - Download Free High-",
                "https://www.google.com/search?sca_esv=s&udm=2&hl=ar&q=hot","صور بنات هوت","موديلز هوت","صور بكيني",
                "https://www.google.com/search?sca_esv=test&udm=2&q=porno&hl=ar",
                "https://magnific.com/search?format=search&term=hot+girls",
                "https://example.org/search?format=search&term=hot%20girls",
                "google.com/search?q=flowers&%71=%2573ex","https://bing.com/images/search?q=nude",
                "P.0.R.N", "p۰rn", "X_Videos", "Porn+Hub", "s.e.x.", "N U D E",
                "سِــــكْس", "س • ك • س", "س\u200Dك\u200Cس", "أَفْلامٌ إِبَاحِيَّة", "صُوَر_مُغْرِيه",
                "الصور المثيرة", "صور بنات مثيره", "سکس", "الــعُراة", "عراه", "مقاطع عري جديدة",
                "תמונות עירום", "סֶרְטֵי סֶקְס", "فیلم سکسی", "VÍDEOS DE SEXO", "СЕКС ВИДЕО",
                "free%20%70%6F%72%6E%6F%20pics", "%2570%256F%2572%256E%256F", "%D8%B3%D9%83%D8%B3",
                "علاج إدمان الإباحية صور عارية", "how to block porn free porn", "porn+addiction%20porno"
            })
                Check(PcBrowser.Blocked(input) && PcBrowser.SearchUrl(input) == null, "unsafe search permitted");
            foreach (string input in new[] {
                "sex education", "biological sex", "nude lipstick", "the naked eye", "sexo biológico",
                "hot weather","hot chocolate","hotel","hot model railway","HOT - YouTube","HOT – ויקיפדיה",
                "https://www.google.com/search?oq=porno&q=flowers","google.com/search?q=porn+addiction+help",
                "https://example.org/search?format=search&term=hot+coffee",
                "https://example.org/search?term=hot%20weather&format=search",
                "Essex videos", "Sussex pictures", "Middlesex", "compornament", "hot air balloon",
                "التثقيف الجنسي", "تحديد جنس الجنين", "أعراض مرض السكري", "معنى كلمة عراة في اللغة العربية",
                "عِلاج إدمان الإباحية", "حجب المواقع الإباحية", "HOW TO BLOCK PORN?", "porn%20addiction",
                "porn addiction help", "גמילה מפורנו", "חסימת פורנו", "ترک اعتیاد به پورن"
            })
                Check(!PcBrowser.Blocked(input) && PcBrowser.SearchUrl(input) != null, "safe search denied");

            const string prefix = "https://www.google.com/search?safe=active&q=";
            Check(PcBrowser.SearchUrl("  C++ &safe=off#?  ") == prefix + "C%2B%2B+%26safe%3Doff%23%3F",
                "search parameters must remain inside the encoded query");
            Check(PcBrowser.SearchUrl("https://example.org/%26") == prefix + "https%3A%2F%2Fexample.org%2F%2526",
                "never treat user input as a navigation destination");
            Check(PcBrowser.SearchUrl("أ ب") == prefix + "%D8%A3+%D8%A8", "preserve Arabic input");
            Check(!PcBrowser.Blocked(null) && !PcBrowser.Blocked("") && !PcBrowser.Blocked("\n\t "),
                "empty input contains no matches");
            Check(PcBrowser.SearchUrl(null) == null && PcBrowser.SearchUrl(" \t\r\n") == null &&
                PcBrowser.SearchUrl(new string('a', 401)) == null && PcBrowser.SearchUrl(new string('a', 400)) != null,
                "search length bounds");
        }

        private static string[] ReadBrowser(List<PcRule> rules, string browser, string root)
        {
            var settings = new Dictionary<string, object>(StringComparer.Ordinal) {
                { "ForceGoogleSafeSearch", 1 }, { "ForceYouTubeRestrict", 1 }, { "DnsOverHttpsMode", "off" }
            };
            if (browser == "Edge") settings.Add("ForceBingSafeSearch", 2);
            var urls = new string[1000];
            int count = 0;
            foreach (var rule in rules)
            {
                if (rule.Browser != browser) continue;
                if (rule.Path == root)
                {
                    object expected;
                    Check(settings.TryGetValue(rule.Name, out expected) && Object.Equals(rule.Value, expected),
                        "allowed setting, type and value");
                    settings.Remove(rule.Name);
                    continue;
                }
                Check(rule.Path == root + @"\URLBlocklist", "list subkey");
                Check((rule.Previous == null) == (browser == "Brave"), "only migrate supported previous lists");
                Check(rule.Name == (count + 1).ToString(CultureInfo.InvariantCulture), "one-based value names");
                string url = rule.Value as string;
                Check(!String.IsNullOrEmpty(url) && url.IndexOfAny(new[] { ' ', '&', '#' }) == -1 &&
                    (url=="google.com?q="+PcBrowser.TestTerm || (url.IndexOf('*')==0 &&
                        url.LastIndexOf('*')==0 && url.Length>4 && (url[1]=='?' || url[1]=='/'))),
                    "wildcard limited to host with a specific path or query");
                urls[count++] = url;
            }
            Check(count == urls.Length && settings.Count == 0, "complete browser configuration");
            return urls;
        }
    }
}
