using System;
using System.Collections.Generic;
using System.Linq;

namespace Sitr.Activation
{
    // Simulate the machine and registry. Do not invoke elevation, DNS or service APIs.
    internal static class PcControllerTests
    {
        private const string Chrome = @"SOFTWARE\Policies\Google\Chrome";
        private const string Edge = @"SOFTWARE\Policies\Microsoft\Edge";
        private const string Brave = @"SOFTWARE\Policies\BraveSoftware\Brave";
        private const string ListKey = @"\URLBlocklist";
        private const string Google = "ForceGoogleSafeSearch";
        private const string Video = "ForceYouTubeRestrict";

        private static void Check(bool condition, string test)
        {
            if (!condition) throw new Exception("PC controller check failed: " + test);
        }

        private static void Reject(Action change, string test)
        {
            try { change(); }
            catch (InvalidOperationException) { return; }
            throw new Exception("PC controller unexpectedly accepted " + test);
        }

        private static void RejectCode(PcController controller, int code)
        {
            try { controller.Change((PcOption)code); }
            catch (ArgumentException) { return; }
            throw new Exception("PC controller accepted unsupported code " + code);
        }

        private sealed class Memory : IPcValues
        {
            private readonly Dictionary<string, Dictionary<string, object>> keys =
                new Dictionary<string, Dictionary<string, object>>(StringComparer.OrdinalIgnoreCase);
            internal int Writes, FailAt;
            internal bool SameExternalValue, Drift;
            internal string RefuseRollback;
            internal bool RollbackRefused;

            internal Dictionary<string, object> Key(string path)
            {
                Dictionary<string, object> key;
                if (!keys.TryGetValue(path, out key))
                    keys[path] = key = new Dictionary<string, object>(StringComparer.OrdinalIgnoreCase);
                return key;
            }
            public Dictionary<string, object> Read(string path)
            {
                return new Dictionary<string, object>(Key(path), StringComparer.OrdinalIgnoreCase);
            }
            public void Add(string path, string name, object value)
            {
                Check(!Key(path).ContainsKey(name), "overwriting a prior value");
                if (path != PcPolicies.Journal && ++Writes == FailAt) {
                    if (SameExternalValue) Key(path).Add(name, value);
                    throw new InvalidOperationException("simulated failed policy write");
                }
                Key(path).Add(name, value);
                if (Drift && path == Chrome && name == Google) Key(path)[name] = 0;
            }
            public void Forget(string path, string name, object expected)
            {
                object current;
                if (!Key(path).TryGetValue(name, out current) || !Object.Equals(current, expected)) return;
                if (path != PcPolicies.Journal && name == RefuseRollback && Writes >= FailAt) {
                    RollbackRefused = true;
                    throw new InvalidOperationException("simulated rollback failure");
                }
                Key(path).Remove(name);
            }
            internal int Count { get { return keys.Values.Sum(k => k.Count); } }
        }

        private sealed class Machine : PcHost
        {
            internal PcDns Dns = new PcDns { Exceptions = 3 };
            internal PcEngine Service;
            internal string Abort;
            internal readonly List<string> Calls = new List<string>();
            private PcDns prior;

            internal override PcDns Read() { return Dns; }
            internal override PcEngine Engine() { return Service; }
            internal override void Install()
            {
                Check(!Dns.HasRoot && !Dns.Conflict && !Dns.TriplePending, "replacing existing DNS");
                Calls.Add("family");
                Dns = new PcDns { Family=true, HasRoot=true, Owned=true, Exceptions=Dns.Exceptions };
                if (Abort == "family") throw new InvalidOperationException("interrupted install");
            }
            internal override void Restore()
            {
                Check(Dns.Owned && !Dns.TriplePending, "restoring unowned or active DNS");
                Calls.Add("restore");
                Dns = new PcDns { Exceptions=Dns.Exceptions };
            }
            internal override void Start()
            {
                Check(Service == PcEngine.Absent, "existing service");
                Calls.Add("start");
                if (Abort == "concurrent") {
                    Dns = new PcDns { HasRoot=true, Triple=true, TriplePending=true };
                    Service = PcEngine.Running;
                    throw new InvalidOperationException("another installation became active");
                }
                Service = PcEngine.FileOnly;
                if (Abort == "start") throw new InvalidOperationException("failed preflight");
                Service = Abort == "stopped" ? PcEngine.Stopped : PcEngine.Running;
            }
            internal override void UpdateService(Func<bool> verify)
            {
                Check(Service == PcEngine.RunningOlder || Service == PcEngine.StoppedOlder, "wrong upgrade target");
                var previous = Service;
                Calls.Add("update");
                Service = Abort == "stopped" ? PcEngine.Stopped : PcEngine.Running;
                try {
                    if (!verify()) throw new InvalidOperationException("failed upgrade verification");
                } catch {
                    Calls.Add("rollback");
                    Service = previous;
                    throw;
                }
            }
            internal override void SwitchOn()
            {
                Check(Service == PcEngine.Running && !Dns.TriplePending, "premature DNS switch");
                Calls.Add("on");
                prior = Dns;
                Dns = new PcDns { TriplePending=true, Owned=prior.Owned, Exceptions=prior.Exceptions };
                if (Abort == "on") throw new InvalidOperationException("interrupted DNS switch");
                Dns.Triple = Dns.HasRoot = true;
            }
            internal override void SwitchOff()
            {
                Check(Dns.TriplePending && prior != null, "restore without saved route");
                Calls.Add("off");
                if (Abort == "off") throw new InvalidOperationException("DNS still uses service");
                Dns = prior;
                prior = null;
            }
            internal override void Remove()
            {
                Check(!Dns.TriplePending && !Dns.Triple && !Dns.Conflict, "removing live resolver");
                Check(Service != PcEngine.Foreign && Service != PcEngine.Absent, "removing unowned service");
                Calls.Add("remove");
                Service = PcEngine.Absent;
            }
            internal override bool Test()
            {
                Check(Dns.Family || (Dns.Triple && Service == PcEngine.Running), "testing before switch");
                Calls.Add("test");
                if (Abort == "crash") Service = PcEngine.Stopped;
                if (Abort == "route") Dns = new PcDns { Conflict=true };
                return Abort != "test" && Abort != "off";
            }
            internal void Sequence(string expected)
            {
                string actual = String.Join(",", Calls);
                Check(actual == expected, expected + " vs " + actual);
                Calls.Clear();
            }
        }

        private static void Flags()
        {
            for (int i = -1; i < 256; i++)
            {
                bool valid = (i > 0 && i <= 15) || (i%2==0 && ((i>=16 && i<=30) || (i>=128 && i<=142)));
                Check(PcController.Valid((PcOption)i) == valid, "combination " + i);
            }
            var machine = new Machine();
            var values = new Memory();
            var controller = new PcController(machine, values);
            foreach (int code in new[] { Int32.MinValue, -1, 0, 17, 31, 32, 33, 48, 64, 68, 80, 96, 129, 143, 144, 158, Int32.MaxValue })
                RejectCode(controller, code);
            Check(values.Count == 0 && machine.Calls.Count == 0, "invalid options must not mutate");
            var status = new PcStatus { Dns=machine.Dns, Browsers=PcPolicies.Read(values) };
            Check(status.CanInstall && status.CanStart, "clean machine");
            status.Dns = null;
            Check(!status.CanInstall && !status.CanStart, "unreadable DNS");
            status.Dns = machine.Dns;
            status.Engine = PcEngine.Foreign;
            Check(!status.CanStart, "unmanaged service");
            status.Engine = PcEngine.FileOnly;
            Check(!status.CanStart, "partial service install");
            status.Engine = PcEngine.Running;
            status.Dns = new PcDns { HasRoot=true, Triple=true, TriplePending=true };
            Check(!status.CanInstall && !status.CanStart, "no changes to active DNS");
            status.Engine = PcEngine.RunningDifferent;
            Check(!status.CanInstall && !status.CanStart, "do not replace a different live resolver");
        }

        private static void BrowserPolicies()
        {
            var older = new Memory();
            foreach(var rule in PcBrowser.Rules().Where(r=>r.Previous!=null)) {
                older.Key(rule.Path)[rule.Name]=rule.Previous;
                older.Key(PcPolicies.Journal)[rule.Browser+".Url."+rule.Name]=rule.Previous;
            }
            Check(PcPolicies.Read(older).OlderWords,"recognize previous search paths");
            var upgrade = new PcController(new Machine(),older);
            older.FailAt=200;
            Reject(()=>upgrade.Change(PcOption.Words),"interrupted word upgrade");
            Check(older.Count==4000 && (string)older.Key(Chrome+ListKey)["2"]=="bing.com/search?q=porn",
                  "restore old rules after interruption");
            upgrade.Change(PcOption.Words);
            Check(!PcPolicies.Read(older).OlderWords && older.Key(Chrome+ListKey).Values.Contains("*?q=porno"),
                  "upgrade owned rules to cover image navigation");
            int writes = older.Writes;
            upgrade.Change(PcOption.Words);
            Check(older.Count==6000 && older.Writes==writes, "repeat upgrade keeps all three lists");
            var machine = new Machine();
            var values = new Memory();
            var controller = new PcController(machine, values);
            values.Key(Chrome)["HomepageLocation"] = "https://example.org/";
            values.Key(Chrome)[Video] = 2; // Existing strict setting.
            values.Key(Edge)[Google] = 1; // Equivalent does not imply ownership.
            controller.Change(PcController.Browser);
            var state = PcPolicies.Read(values);
            Check(state.ChromeCount == 1000 && state.EdgeCount == 1000 && state.BraveCount == 1000,
                "three complete lists");
            Check(state.Ready == PcOption.None && state.Conflicts == PcOption.None, "all options satisfied");
            Check(values.Key(PcPolicies.Journal).Count == 3008 && values.Writes == 3008, "claim new policies only");
            controller.Change(PcController.Browser);
            Check(values.Writes == 3008, "idempotent repeat");
            values.Key(Chrome + ListKey)["2"] = "other.example";
            values.Key(Edge)[Video] = 2;
            controller.Change(PcController.Browser);
            Check(values.Writes == 3008 && values.Key(PcPolicies.Journal).Count == 3008,
                "repeat installation preserves claims and policies");
            Check((int)values.Key(Chrome)[Video] == 2 && (int)values.Key(Edge)[Video] == 2 &&
                (int)values.Key(Edge)[Google] == 1 && (string)values.Key(Chrome + ListKey)["2"] == "other.example" &&
                (string)values.Key(Chrome)["HomepageLocation"] == "https://example.org/", "preserve external changes");
            machine.Sequence("");
        }

        private static void AddBraveToExistingInstall()
        {
            // Earlier releases stored the two complete word lists plus two scalar
            // settings. All other existing values belong to the administrator.
            var values = new Memory();
            foreach (PcRule r in PcBrowser.Rules().Where(r => r.Browser != "Brave"))
            {
                values.Key(r.Path)[r.Name] = r.Value;
                if (PcPolicies.Group(r) == PcOption.Words)
                    values.Key(PcPolicies.Journal)[r.Browser + ".Url." + r.Name] = r.Value;
                else if (r.Name == Google)
                    values.Key(PcPolicies.Journal)[r.Browser + "." + r.Name] = r.Value;
            }
            var before = values.Read(PcPolicies.Journal);
            var state = PcPolicies.Read(values);
            Check(before.Count == 2002 && state.ChromeCount == 1000 && state.EdgeCount == 1000 &&
                state.BraveCount == 0 && !state.OlderWords && state.Ready == PcController.Browser &&
                state.Additions.Count == 1003 && state.Additions.All(r => r.Browser == "Brave"),
                "offer only the missing Brave policies");
            var controller = new PcController(new Machine(), values);
            values.FailAt = 53;
            Reject(() => controller.Change(PcOption.Words), "partial Brave installation");
            Check(values.Count == 4009 && values.Key(Brave + ListKey).Count == 0,
                "Brave rollback keeps prior installation");
            controller.Change(PcOption.Words);
            state = PcPolicies.Read(values);
            Check(state.BraveCount == 1000 && state.Ready == (PcOption.YouTube | PcOption.Safe)
                && values.Key(Brave).Count == 0, "word-only installation respects separate choices");
            var claims = values.Key(PcPolicies.Journal);
            Check(claims.Count == 3002 && before.All(pair => Object.Equals(claims[pair.Key], pair.Value)),
                "prior claims are unchanged");
            Check(values.Writes == 1053 && state.ChromeCount == 1000 && state.EdgeCount == 1000,
                "Chrome and Edge were not rewritten");
            values.Key(Brave + ListKey)["70"] = "preserved.example";
            controller.Change(PcOption.Words);
            Check(claims.Count == 3002 && values.Key(Brave + ListKey).Count == 1000 &&
                (string)values.Key(Brave + ListKey)["70"] == "preserved.example",
                "retain other Brave rules alongside a manually changed value");
            state = PcPolicies.Read(values);
            Check((state.Conflicts & PcOption.Words) != 0 && state.BraveCount == 999 &&
                (state.Ready & PcOption.Words) == 0, "leave a changed Brave blocklist alone");
        }

        private static void ExistingLists()
        {
            var values = new Memory();
            var machine = new Machine();
            var controller = new PcController(machine, values);
            values.Key(Chrome + ListKey)["1"] = "site.example";
            values.Key(Chrome + @"\URLAllowlist")["1"] = "exception.example";
            values.Key(Chrome)["ForceGoogleSafeSearch"] = 0;
            var state = PcPolicies.Read(values);
            Check(state.HasAllowList && (state.Conflicts & PcOption.Words) != 0 &&
                (state.Conflicts & PcOption.Safe) != 0, "report pre-existing browser policy");
            Check(!state.Additions.Any(r => r.Path == Chrome + ListKey), "never fill a foreign list");
            controller.Change(PcOption.Words | PcOption.Safe);
            Check(values.Key(Chrome + ListKey).Count == 1 && values.Key(Edge + ListKey).Count == 1000 &&
                (int)values.Key(Chrome)[Google] == 0, "independent browser additions");
            Check((string)values.Key(Chrome + @"\URLAllowlist")["1"] == "exception.example" &&
                (string)values.Key(Chrome + ListKey)["1"] == "site.example",
                "prior block and allow lists remain");
            values.Key(Edge + @"\URLBlacklist")["1"] = "old.example";
            values.Key(Brave + ListKey)["9"] = "prior.example";
            values.Key(Brave)[Video] = 2;
            Check(!PcPolicies.Read(values).Additions.Any(r => PcPolicies.Group(r) == PcOption.Words),
                "custom and legacy lists prevent additions");
            controller.Change(PcController.Browser);
            Check((string)values.Key(Edge + @"\URLBlacklist")["1"] == "old.example" &&
                (int)values.Key(Brave)[Video] == 2 &&
                (string)values.Key(Brave + ListKey)["9"] == "prior.example", "Brave policies preserved");
        }

        private static void Rollback()
        {
            var concurrent = new Memory { FailAt=1, SameExternalValue=true };
            Reject(() => new PcController(new Machine(), concurrent).Change(PcOption.YouTube), "concurrent write");
            Check(concurrent.Count == 1 && (int)concurrent.Key(Chrome)[Video] == 1,
                "failed add does not confer ownership of an identical external value");
            var drift = new Memory { Drift=true };
            Reject(() => new PcController(new Machine(), drift).Change(PcOption.Safe), "changed during write");
            Check(drift.Count == 1 && (int)drift.Key(Chrome)[Google] == 0,
                "verify written values and retain changes made by others");
            var repair = new Memory { FailAt=2 };
            repair.Key(PcPolicies.Journal)["Chrome."+Google] = 1;
            Reject(() => new PcController(new Machine(), repair).Change(PcOption.Safe), "incomplete policy repair");
            Check(repair.Count == 1 && (int)repair.Key(PcPolicies.Journal)["Chrome."+Google] == 1,
                "a failed repair keeps existing claims for the next attempt");
            var machine = new Machine();
            var values = new Memory { FailAt=1100 };
            var controller = new PcController(machine, values);
            values.Key(Chrome)[Video] = 2;
            Reject(() => controller.Change(PcController.Browser | PcOption.Family), "partial list write");
            machine.Sequence("family,test,restore");
            Check(!machine.Dns.Owned && values.Count == 1 && (int)values.Key(Chrome)[Video] == 2,
                "undo both browsers, claims and newly installed family DNS");
            foreach (var step in new[] { "family", "test" })
            {
                machine.Abort = step;
                Reject(() => controller.Change(PcOption.Family | PcOption.Safe), "family " + step);
                machine.Sequence(step == "family" ? "family,restore" : "family,test,restore");
                Check(!machine.Dns.HasRoot && values.Count == 1, "family rollback before browser changes");
            }
        }

        private static void PartialRollback()
        {
            // Four rules are upgraded before the fifth write fails. The registry
            // rejects rollback of rule 2 but the other originals must be restored.
            var values = new Memory { FailAt=5, RefuseRollback="2" };
            var list = values.Key(Chrome + ListKey);
            var claims = values.Key(PcPolicies.Journal);
            var rules = PcBrowser.Rules().Where(r => r.Browser == "Chrome" && r.Previous != null)
                .Take(6).ToList();
            foreach (var rule in rules) {
                list.Add(rule.Name, rule.Previous);
                claims.Add("Chrome.Url." + rule.Name, rule.Previous);
            }
            var controller = new PcController(new Machine(), values);
            Reject(() => controller.Change(PcOption.Words), "partial upgrade and failed rollback");
            Check(values.RollbackRefused && values.Count == 12, "retain every claim after rollback failure");
            foreach (var rule in rules) {
                object expected = rule.Name == "2" ? rule.Value : rule.Previous;
                Check(Object.Equals(list[rule.Name], expected) &&
                    Object.Equals(claims["Chrome.Url." + rule.Name], expected),
                    "retain old rules and their matching claims " + rule.Name);
            }
            values.RefuseRollback = null;
            controller.Change(PcOption.Words);
            Check(PcPolicies.Read(values).ChromeCount == 1000, "complete interrupted upgrade on retry");
        }

        private static void Service()
        {
            foreach (string fault in new[] { "start", "stopped", "on", "test", "crash" })
            {
                var broken = new Machine { Abort=fault };
                var api = new PcController(broken, new Memory());
                Reject(() => api.Change(PcOption.Triple), "triple " + fault);
                broken.Sequence(fault == "test" || fault == "crash" ? "start,on,test,off,remove" :
                    fault == "on" ? "start,on,off,remove" : "start,remove");
                Check(!broken.Dns.TriplePending && broken.Service == PcEngine.Absent, "abort recovery");
            }
            {
                var prior = new PcDns { HasRoot=true, Family=true, Owned=true, Exceptions=5 };
                var failed = new Machine { Dns=prior, Abort="test" };
                var api = new PcController(failed, new Memory());
                Reject(() => api.Change(PcOption.Triple), "unsuccessful switch from family DNS");
                failed.Sequence("start,on,test,off,remove");
                Check(failed.Dns == prior && failed.Dns.Family && failed.Dns.Owned &&
                    failed.Dns.Exceptions == 5, "preserve earlier family DNS and exceptions");
            }
            foreach (string fault in new[] { "off", "concurrent" }) {
                var interrupted = new Machine { Abort=fault };
                var api = new PcController(interrupted, new Memory());
                Reject(() => api.Change(PcOption.Triple), "cannot restore DNS " + fault);
                interrupted.Sequence(fault == "off" ? "start,on,test,off" : "start");
                Check(interrupted.Service == PcEngine.Running && interrupted.Dns.Triple, "keep live resolver");
            }
            var machine = new Machine();
            var values = new Memory();
            var controller = new PcController(machine, values);
            controller.Change(PcOption.Family | PcOption.Safe);
            machine.Sequence("family,test");
            controller.Change(PcOption.Triple);
            machine.Sequence("start,on,test");
            var active = machine.Dns;
            int settings = values.Count;
            RejectCode(controller, 32);
            RejectCode(controller, 64);
            Reject(() => controller.Change(PcOption.Family), "replace active DNS");
            Reject(() => controller.Change(PcOption.Triple), "replace active service");
            controller.Change(PcOption.Safe);
            values.FailAt = values.Writes + 10;
            Reject(() => controller.Change(PcOption.Words), "browser fault with active service");
            Check(machine.Dns == active && machine.Dns.Triple && machine.Service == PcEngine.Running &&
                values.Count == settings && PcPolicies.Read(values).BraveCount == 0, "protect existing installation");
            machine.Sequence("");
        }

        private static void UpdateService()
        {
            var active = new PcDns { HasRoot=true, Triple=true, TriplePending=true, Exceptions=5 };
            var status = new PcStatus { Dns=active, Engine=PcEngine.RunningOlder };
            Check(status.SiteUpdate && !status.CanUpdateSites, "version alone cannot authorize replacement");
            status.VerifiedLegacy = true;
            var values = new Memory();
            var machine = new Machine { Dns=active };
            var controller = new PcController(machine, values);
            foreach (var engine in new[] { PcEngine.RunningOlder, PcEngine.StoppedOlder }) {
                status.Engine = machine.Service = engine;
                Check(status.CanUpdateSites && !status.CanStart, "offer upgrade on existing triple route");
                controller.Change(PcOption.UpdateTriple);
                machine.Sequence("update,test");
                status.Engine = machine.Service;
                Check(!status.CanUpdateSites && !status.SiteUpdate && machine.Service == PcEngine.Running &&
                    machine.Dns == active && active.Triple && active.Exceptions == 5, "upgrade keeps DNS and exceptions");
            }
            foreach (var engine in new[] { PcEngine.Absent, PcEngine.Foreign, PcEngine.FileOnly,
                PcEngine.RunningDifferent, PcEngine.Running, PcEngine.Stopped }) {
                status.Engine = machine.Service = engine;
                Check(!status.CanUpdateSites, "no replacement offered for " + engine);
                Reject(() => controller.Change(PcOption.UpdateTriple), "wrong service " + engine);
            }
            status.Engine = machine.Service = PcEngine.RunningOlder;
            foreach (var dns in new[] { null, new PcDns { Family=true }, new PcDns { TriplePending=true },
                new PcDns { Triple=true, Conflict=true } }) {
                status.Dns = machine.Dns = dns;
                Check(!status.CanUpdateSites, "unknown or conflicting route");
                Reject(() => controller.Change(PcOption.UpdateTriple), "inactive or conflicting route");
            }
            machine.Sequence("");
            foreach (string fault in new[] { "stopped", "test", "crash", "route" }) {
                machine.Dns = active;
                machine.Abort = fault;
                Reject(() => controller.Change(PcOption.UpdateTriple), "upgrade " + fault);
                machine.Sequence(fault == "stopped" ? "update,rollback" : "update,test,rollback");
                Check(machine.Service == PcEngine.RunningOlder && (fault == "route" ? machine.Dns.Conflict :
                    machine.Dns == active), "recover the service without rewriting DNS");
            }
            Check(values.Count == 0 && values.Writes == 0, "service update leaves browser policies untouched");
        }

        private static void Conflicts()
        {
            var machine = new Machine();
            var values = new Memory();
            var controller = new PcController(machine, values);
            foreach (var dns in new[] { new PcDns { Conflict=true }, new PcDns { TriplePending=true },
                new PcDns { Triple=true } })
            {
                machine.Dns = dns;
                Reject(() => controller.Change(PcOption.Family | PcOption.Words), "existing DNS");
                Reject(() => controller.Change(PcOption.Triple), "conflicting DNS");
            }
            machine.Dns = new PcDns { HasRoot=true, Family=true };
            Reject(() => controller.Change(PcOption.Family), "existing family rule");
            Reject(() => controller.Change(PcOption.Triple), "unowned family rule");
            machine.Service = PcEngine.Foreign;
            Reject(() => controller.Change(PcOption.Triple), "unowned service");
            Check(machine.Service == PcEngine.Foreign && machine.Dns.Family && values.Count == 0,
                "foreign settings untouched");
            machine.Sequence("");
        }

        private static PcStatus Inspect(Machine machine,Memory values) {
            return new PcStatus { Dns=machine.Dns, Engine=machine.Service, Browsers=PcPolicies.Read(values) };
        }

        private static void ProtectionJourney()
        {
            var b=new PcPolicies { Ready=PcController.Browser };
            var s=new PcStatus { Browsers=b,Dns=new PcDns() };
            Check(s.Card==PcCard.New && s.NextAction==PcAction.Activate,"fresh machine offers activation");

            s.Engine=PcEngine.Running;
            s.Dns=new PcDns { HasRoot=true,Triple=true,TriplePending=true };
            Check(s.Card==PcCard.Incomplete && s.NextAction==PcAction.Complete &&
                s.CombinedOptions==PcController.Browser,"resume without reinstalling DNS");
            b.Ready=PcOption.Words;
            b.OlderBrowsers.Add("Chrome");
            b.BraveCount=b.EdgeCount=1000;
            Check(s.Card==PcCard.Update && s.NextAction==PcAction.Update &&
                s.CombinedOptions==PcOption.Words && !s.WordsSaved,"only browser rules need an update");
            b.Ready|=PcOption.YouTube;
            Check(s.NextAction==PcAction.Complete,"new restrictions cannot be presented as only a rules update");

            b.OlderBrowsers.Clear();
            b.Ready=PcOption.None;
            b.ChromeCount=1000;
            Check(s.Card==PcCard.Saved && s.NextAction==PcAction.Test && s.CombinedSettingsSaved,
                "saved settings still need live testing");
            s.Dns=null;
            Check(s.Card==PcCard.Saved && !s.CombinedSettingsSaved && s.NextAction==PcAction.Recheck,
                "browser readback cannot claim working DNS");
            b.HasAllowList=true;
            b.Ready=PcOption.Safe;
            Check(s.Card==PcCard.Review && s.NextAction==PcAction.ApplyAvailable &&
                s.CombinedOptions==PcOption.Safe,"only compatible changes when DNS is unknown");

            b.HasAllowList=false;
            b.Ready=PcOption.None;
            s.Dns=new PcDns { HasRoot=true,Triple=true,TriplePending=true };
            s.Engine=PcEngine.RunningOlder;
            Check(s.Card==PcCard.Update && s.NextAction==PcAction.Recheck && s.CombinedOptions==PcOption.None,
                "show older filter but never replace an unverified service");
            s.VerifiedLegacy=true;
            Check(s.NextAction==PcAction.Update && s.CombinedOptions==PcOption.UpdateTriple,
                "only verified service needs an update");
        }

        private static void CombinedProtection()
        {
            const PcOption all=PcController.Browser|PcOption.Triple;
            var machine=new Machine();
            var values=new Memory();
            var controller=new PcController(machine,values);
            var plan=Inspect(machine,values).CombinedOptions;
            Check(plan==all && (plan&PcOption.Family)==0,"one route and all browser options");
            string notice=PcController.Summary(plan);
            Check(notice.Contains("CleanBrowsing") && notice.Contains("Cloudflare Family") && notice.Contains("AdGuard Family") &&
                notice.Contains("جميع مستخدمي") && notice.Contains("الكلمات") && notice.Contains("البحث الآمن") &&
                notice.Contains("ليوتيوب") && notice.Contains("لا يتيح"),"disclose every combined change");
            controller.Change(plan);
            machine.Sequence("start,on,test");
            var saved=Inspect(machine,values);
            Check(saved.CombinedSettingsSaved && saved.CombinedOptions==PcOption.None && values.Writes==3010,
                "no duplicate changes once full settings are saved");

            // An owned family rule may be converted, but existing safe-search settings
            // must not be requested twice and more specific DNS exceptions must stay.
            machine=new Machine();
            values=new Memory();
            controller=new PcController(machine,values);
            controller.Change(PcOption.Family|PcOption.Safe);
            machine.Sequence("family,test");
            plan=Inspect(machine,values).CombinedOptions;
            Check(plan==(PcOption.Triple|PcOption.Words|PcOption.YouTube),"only missing protection on owned family DNS");
            controller.Change(plan);
            machine.Sequence("start,on,test");
            Check(Inspect(machine,values).CombinedSettingsSaved && values.Writes==3010 &&
                machine.Dns.Exceptions==3,"combined upgrade preserves family exceptions and policies");

            // DNS failure must restore the original route before any browser writes.
            machine=new Machine{Abort="test"};
            values=new Memory();
            controller=new PcController(machine,values);
            Reject(()=>controller.Change(all),"combined DNS failure");
            machine.Sequence("start,on,test,off,remove");
            Check(values.Writes==0 && !machine.Dns.HasRoot,"do not apply browser policies on an unverified new route");
            machine.Abort=null;
            values.FailAt=40;
            Reject(()=>controller.Change(all),"combined browser failure");
            machine.Sequence("start,on,test");
            var retry=Inspect(machine,values);
            Check(retry.TripleRunning && !retry.CombinedSettingsSaved && retry.CombinedOptions==PcController.Browser &&
                values.Count==0,"retry only browser writes after their transaction fails");
            controller.Change(retry.CombinedOptions);
            machine.Sequence("");
            Check(Inspect(machine,values).CombinedSettingsSaved,"retry completes previously partial setup");

            machine=new Machine{Dns=new PcDns{HasRoot=true,Family=true,Owned=false}};
            values=new Memory();
            controller=new PcController(machine,values);
            values.Key(Chrome+ListKey)["1"]="another.example";
            plan=Inspect(machine,values).CombinedOptions;
            Check(plan==PcController.Browser,"skip third-party DNS while offering compatible browser rules");
            Reject(()=>controller.Change(all),"new third-party DNS between check and approval");
            Check(values.Writes==0,"no writes on stale combined approval");
            controller.Change(plan);
            var partial=Inspect(machine,values);
            machine.Sequence("");
            Check(!partial.CombinedSettingsSaved && partial.CombinedOptions==PcOption.None &&
                partial.Browsers.EdgeCount==1000 && partial.Browsers.BraveCount==1000 &&
                values.Key(Chrome+ListKey).Count==1 && (string)values.Key(Chrome+ListKey)["1"]=="another.example",
                "do not take ownership of unrelated policies or signal complete coverage");

            machine=new Machine{Service=PcEngine.RunningOlder,Dns=new PcDns{Triple=true,HasRoot=true,TriplePending=true}};
            values=new Memory();
            var older=Inspect(machine,values);
            Check(older.CombinedOptions==PcController.Browser,"do not offer an unverified DNS update");
            older.VerifiedLegacy=true;
            Check(older.CombinedOptions==(PcController.Browser|PcOption.UpdateTriple),"merge a verified DNS update");
            new PcController(machine,values).Change(older.CombinedOptions);
            machine.Sequence("update,test");
            Check(Inspect(machine,values).CombinedSettingsSaved,"update without installing a second resolver");
        }

        private static void FilterNotices()
        {
            const string legacy = "0B23BFD41C592FC3A6C6B0FBC28EA7492B725AECBFB891CFBA1E39AFB9376177";
            const string v117 = "25AFE955F8239F3EAEEC26E3A545557128528F681095F1A841A9761040854155";
            const string v118 = "D78E8AB9F556C4BE0F0042762A7B2F46A75D36FC681A00BF4C8B66B1CF02A3F4";
            const string preview = "F57C9B245243F3FA58E3EB80AA3C208CD87A42FABA0DF20119BDE3546DC71DA5";
            var previous = new[] {legacy,v117,v118,preview};
            string current;
            using(var stream=typeof(PcService).Assembly.GetManifestResourceStream("Sitr.dns"))
            using(var sha=System.Security.Cryptography.SHA256.Create())
                current=BitConverter.ToString(sha.ComputeHash(stream)).Replace("-","");
            foreach(var digest in previous) {
                Check(PcService.IsPreviousRelease(digest) && PcService.IsReleasePair(digest,current) &&
                    PcService.IsReleasePair(current,digest), "upgrade and recovery support each published resolver");
                Check(!previous.Any(old=>PcService.IsReleasePair(digest,old)),
                    "a previous release cannot replace another previous release");
                Check(PcService.InstalledState(true,digest,current,null,null,null)==PcEngine.RunningOlder &&
                    PcService.InstalledState(false,digest,current,null,null,null)==PcEngine.StoppedOlder,
                    "pinned resolver with missing metadata");
            }
            Check(!PcService.IsReleasePair(current,current) && !PcService.IsReleasePair("other",current) &&
                !PcService.IsReleasePair(current,"other"), "no unpinned or cross-release replacements");
            var state = new PcStatus { Browsers=PcPolicies.Read(new Memory()) };
            Check(!state.FilterUpdate && state.UpdateMessage()=="", "no update on a fresh computer");
            state.Engine=PcService.InstalledState(true,legacy,"new",null,null,null);
            Check(state.SiteUpdate && !state.WordUpdate && state.UpdateMessage().Contains("فلتر المواقع"),
                "the deployed service predates version information");
            state.Engine=PcService.InstalledState(false,"old","new","Sitr","SitrFamilyDNS.exe","1.16.1.0");
            Check(state.SiteUpdate && state.Engine==PcEngine.StoppedOlder, "stopped older resolver");
            state.Engine=PcService.InstalledState(true,"other","new","Sitr","SitrFamilyDNS.exe","1.17.0.0");
            Check(state.SiteUpdate && !PcService.IsPreviousRelease("other"),
                "old version metadata can signal an update but does not authorize replacing a different binary");
            state.Dns=new PcDns {HasRoot=true, Triple=true, TriplePending=true, Exceptions=5};
            string changed="0"+v118.Substring(1);
            state.Engine=PcService.InstalledState(true,changed,current,"Sitr","SitrFamilyDNS.exe","1.18.0.0");
            Check(state.SiteUpdate && !state.CanUpdateSites && !PcService.IsReleasePair(changed,current),
                "a modified 1.18 resolver cannot be replaced by version metadata");
            state.Engine=PcService.InstalledState(true,v118,current,"Sitr","SitrFamilyDNS.exe","1.18.0.0");
            state.VerifiedLegacy=true;
            Check(state.CanUpdateSites && state.UpdateMessage().Contains(FilterRelease.Revision),
                "a verified 1.18 service offers the current site update");
            state.Dns.Conflict=true;
            Check(!state.CanUpdateSites,"a pinned payload cannot override a changed DNS route");
            foreach(string version in new[] { "1.22.0.0", "1.23.0.0", "bad version", null }) {
                state.Engine=PcService.InstalledState(true,"other","new","Sitr","SitrFamilyDNS.exe",version);
                Check(!state.FilterUpdate && state.Engine==PcEngine.RunningDifferent,
                    "a different build alone does not prove an update exists");
            }
            state.Engine=PcService.InstalledState(true,current,current,"Sitr","SitrFamilyDNS.exe","1.22.0.0");
            Check(!state.FilterUpdate && state.Engine==PcEngine.Running, "current resolver");
            state.Engine=PcEngine.Foreign;
            Check(!state.FilterUpdate,"no offer for unknown service");
        }

        private static void ResolverNotices()
        {
            string language=I18n.Tag;
            try {
                foreach(var tag in I18n.Tags) {
                    Check(I18n.Select(tag,false),"read language "+tag);
                    string fallback=DesktopText.ResolverFallback;
                    Check(fallback.Contains("CleanBrowsing") && fallback.Contains("AdGuard Family") &&
                        !String.IsNullOrWhiteSpace(DesktopText.ResolverRunning) &&
                        !String.IsNullOrWhiteSpace(DesktopText.ResolverHint) &&
                        !String.IsNullOrWhiteSpace(DesktopText.BrowserIncomplete),"service notices "+tag);
                    foreach(var route in new[]{PcOption.Triple,PcOption.UpdateTriple}) {
                        string text=PcController.Summary(route);
                        Check(text.Contains(fallback) && text.Contains("Cloudflare Family"),
                            "disclose encrypted providers and temporary fallback "+tag);
                    }
                    foreach(var other in new[]{PcOption.Family,PcController.Browser})
                        Check(!PcController.Summary(other).Contains(fallback),"no fallback outside triple mode "+tag);
                }
            } finally {I18n.Select(language,false);}
        }

        private static void UpdateRecentRules(int generation)
        {
            var values=new Memory();
            foreach(var rule in PcBrowser.Rules().Where(r=>r.Path.EndsWith(ListKey,StringComparison.Ordinal))) {
                object previous=generation==17 || (generation==16 && Int32.Parse(rule.Name)>=991)
                    ? rule.PreviousPhoto : rule.PreviousDirect??rule.PreviousPhoto;
                values.Key(rule.Path)[rule.Name]=previous;
                values.Key(PcPolicies.Journal)[rule.Browser+".Url."+rule.Name]=previous;
            }
            var state=PcPolicies.Read(values);
            var status=new PcStatus { Browsers=state,Engine=PcEngine.Running };
            status.Engine=PcEngine.RunningOlder;
            Check(status.UpdateLabel().Contains("فلتر المواقع") && status.UpdateLabel().Contains("فلتر الكلمات"),
                "both available filters are visible before opening settings");
            status.Engine=PcEngine.Running;
            Check(status.WordUpdate && status.FilterUpdate && !status.SiteUpdate &&
                status.UpdateMessage().Contains("Brave") && status.UpdateMessage().Contains("Chrome") &&
                status.UpdateMessage().Contains("Edge"),"detect rules with the same count on the picker");
            Check(state.OlderBrowsers.SetEquals(new[]{"Chrome","Edge","Brave"}) && state.Conflicts==PcOption.None &&
                state.Additions.Count(r=>PcPolicies.Group(r)==PcOption.Words)==3*999,
                "migrate owned URL lists and retain the unchanged control URL");
            var before=values.Read(PcPolicies.Journal);
            values.FailAt=11;
            Reject(()=>PcPolicies.Apply(values,PcOption.Words),"interrupted image rule upgrade");
            var after=values.Read(PcPolicies.Journal);
            Check(before.Count==after.Count && before.All(x=>Object.Equals(after[x.Key],x.Value)) &&
                values.Count==6000,"interrupted browser migration preserves previous values");
            PcPolicies.Apply(values,PcOption.Words);
            state=PcPolicies.Read(values);
            status.Browsers=state;
            Check(!status.FilterUpdate && status.UpdateMessage()=="","clear applied browser update");
            status.Engine=PcEngine.RunningOlder;
            Check(status.SiteUpdate && !status.WordUpdate && status.FilterUpdate,"service upgrades remain independent");
            Check(!state.OlderWords && state.ChromeCount==1000 && state.EdgeCount==1000 && state.BraveCount==1000,
                "image rule update complete");
            foreach(string browser in new[]{Chrome,Edge,Brave}) {
                var current=values.Key(browser+ListKey);
                Check(current.Values.Contains("*?q=hot+girl") && current.Values.Contains("*?q=hot") &&
                    current.Values.Contains("*/photos/sexy") &&
                    (string)current["1000"]=="google.com?q="+PcBrowser.TestTerm,"retain neutral check");
            }
        }

        internal static void Run()
        {
            Flags();
            ProtectionJourney();
            CombinedProtection();
            FilterNotices();
            ResolverNotices();
            UpdateRecentRules(15);
            UpdateRecentRules(16);
            UpdateRecentRules(17);
            BrowserPolicies();
            AddBraveToExistingInstall();
            ExistingLists();
            Rollback();
            PartialRollback();
            Service();
            UpdateService();
            Conflicts();
        }
    }
}
