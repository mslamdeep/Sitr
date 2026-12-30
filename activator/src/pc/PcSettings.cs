using System;
using System.Collections.Generic;
using System.Linq;
using Microsoft.Win32;

namespace Sitr.Activation
{
    [Flags] internal enum PcOption {
        // Do not reuse the retired removal command values (32 and 64).
        None=0, Family=1, Safe=2, Words=4, YouTube=8, Triple=16, UpdateTriple=128
    }

    internal interface IPcValues {
        Dictionary<string,object> Read(string path);
        void Add(string path,string name,object value);
        void Forget(string path,string name,object expected);
    }

    // Only write new values. Keep existing machine policies, including stronger values.
    internal sealed class PcRegistry : IPcValues, IDisposable {
        private readonly RegistryKey root=RegistryKey.OpenBaseKey(RegistryHive.LocalMachine,RegistryView.Registry64);
        private static object Value(RegistryKey key,string name) {
            object current=key.GetValue(name,null,RegistryValueOptions.DoNotExpandEnvironmentNames);
            if(current==null) return null;
            RegistryValueKind kind=key.GetValueKind(name);
            return kind==RegistryValueKind.String || kind==RegistryValueKind.DWord ? current : new object();
        }
        public Dictionary<string,object> Read(string path) {
            var values=new Dictionary<string,object>(StringComparer.OrdinalIgnoreCase);
            using(var key=root.OpenSubKey(path,false)) if(key!=null)
                foreach(string name in key.GetValueNames()) values.Add(name,Value(key,name));
            return values;
        }
        public void Add(string path,string name,object value) {
            using(var key=root.CreateSubKey(path)) {
                if(key==null || Value(key,name)!=null)throw new InvalidOperationException(I18n.T("تغيّرت سياسة المتصفّح. أعد الفحص."));
                key.SetValue(name,value,value is int?RegistryValueKind.DWord:RegistryValueKind.String);
            }
        }
        public void Forget(string path,string name,object expected) {
            using(var key=root.OpenSubKey(path,true)) {
                if(key==null || !Object.Equals(Value(key,name),expected))return;
                key.DeleteValue(name,false);
                if(Object.Equals(Value(key,name),expected))throw new InvalidOperationException(I18n.T("لم تُرفع قاعدة سِتر."));
            }
        }
        public void Dispose(){root.Dispose();}
    }

    internal sealed class PcPolicies {
        internal const string Journal=@"SOFTWARE\Sitr\BrowserV1";
        private const string ListSuffix=@"\URLBlocklist";
        internal readonly List<PcRule> Additions=new List<PcRule>();
        internal PcOption Ready, Conflicts;
        internal int ChromeCount, EdgeCount, BraveCount;
        internal bool HasAllowList;
        internal readonly HashSet<string> OlderBrowsers=new HashSet<string>(StringComparer.Ordinal);
        internal bool OlderWords { get { return OlderBrowsers.Count!=0; } }

        internal static PcOption Group(PcRule rule) {
            if(rule.Path.EndsWith(ListSuffix,StringComparison.Ordinal))return PcOption.Words;
            if(rule.Name=="ForceYouTubeRestrict")return PcOption.YouTube;
            return PcOption.Safe;
        }
        private static string Tag(PcRule rule) {
            return rule.Browser+"."+(Group(rule)==PcOption.Words?"Url.":"")+rule.Name;
        }
        internal static PcPolicies Read(IPcValues store) {
            var result=new PcPolicies();
            var ours=store.Read(Journal);
            foreach(var group in PcBrowser.Rules(ours).GroupBy(r=>r.Path)) {
                var values=store.Read(group.Key);
                bool words=group.Key.EndsWith(ListSuffix,StringComparison.Ordinal);
                bool otherList=false;
                if(words) {
                    string parent=group.Key.Substring(0,group.Key.Length-ListSuffix.Length);
                    result.HasAllowList|=store.Read(parent+@"\URLAllowlist").Count>0;
                    otherList=store.Read(parent+@"\URLBlacklist").Count>0 ||
                        store.Read(parent).ContainsKey("URLBlocklist") ||
                        values.Count>group.Count() || values.Keys.Except(group.Select(r=>r.Name)).Any();
                    foreach(PcRule r in group) {
                        object item, claim;
                        if(values.TryGetValue(r.Name,out item) &&
                           (!ours.TryGetValue(Tag(r),out claim) || !Object.Equals(claim,item)))otherList=true;
                    }
                }
                foreach(PcRule r in group) {
                    object actual, claim;
                    var type=Group(r);
                    bool exists=values.TryGetValue(r.Name,out actual);
                    bool claimed=ours.TryGetValue(Tag(r),out claim);
                    if(exists && (Object.Equals(actual,r.Value) ||
                            (type==PcOption.YouTube && Object.Equals(actual,2)))) {
                        if(words) {
                            if(r.Browser=="Chrome")result.ChromeCount++;
                            else if(r.Browser=="Edge")result.EdgeCount++;
                            else if(r.Browser=="Brave")result.BraveCount++;
                        }
                        continue;
                    }
                    bool previous=words && !otherList && claimed && claim is string &&
                        (Object.Equals(claim,r.Previous) || Object.Equals(claim,r.PreviousDirect) ||
                         Object.Equals(claim,r.PreviousPhoto)) &&
                        (!exists || Object.Equals(actual,claim));
                    if(previous) {
                        result.OlderBrowsers.Add(r.Browser);
                        // Preserve the exact matched value for conditional replacement and rollback.
                        r.Previous=(string)claim;
                    }
                    if(!previous && (exists || otherList || (claimed && !Object.Equals(claim,r.Value))))result.Conflicts|=type;
                    else {
                        result.Additions.Add(r);
                        result.Ready|=type;
                    }
                }
            }
            return result;
        }

        // Each claim contains only the value created by Sitr, never the user's old settings.
        // Names and policy locations always come from the embedded allowlist.
        internal static void Apply(IPcValues store,PcOption options) {
            var plan=Read(store);
            var claims=store.Read(Journal);
            var touched=new List<PcRule>();
            var prior=new List<PcRule>();
            try {
                foreach(PcRule rule in plan.Additions) {
                    if((Group(rule)&options)==0)continue;
                    string id=Tag(rule);
                    bool newClaim=!claims.ContainsKey(id);
                    if(!newClaim && rule.Previous!=null && Object.Equals(claims[id],rule.Previous)) {
                        prior.Add(rule);
                        store.Forget(rule.Path,rule.Name,rule.Previous);
                        store.Forget(Journal,id,rule.Previous);
                        newClaim=true;
                    }
                    if(newClaim)store.Add(Journal,id,rule.Value);
                    try {store.Add(rule.Path,rule.Name,rule.Value);}
                    catch {
                        if(newClaim)store.Forget(Journal,id,rule.Value);
                        throw;
                    }
                    touched.Add(rule);
                }
                var saved=store.Read(Journal);
                foreach(var group in touched.GroupBy(r=>r.Path)) {
                    var actual=store.Read(group.Key);
                    foreach(var rule in group) {
                        object val, stamp;
                        if(!actual.TryGetValue(rule.Name,out val) || !Object.Equals(val,rule.Value) ||
                           !saved.TryGetValue(Tag(rule),out stamp) || !Object.Equals(stamp,rule.Value))
                            throw new InvalidOperationException(I18n.T("تعذّر تأكيد حفظ إعداد المتصفّح."));
                    }
                }
            } catch {
                // Only reverse writes from this attempt. Preserve pre-existing claims.
                // Failure on one entry must not prevent recovery of other upgraded rules.
                bool incomplete=false;
                foreach(var rule in touched) {
                    try {
                        store.Forget(rule.Path,rule.Name,rule.Value);
                        object original;
                        if(!claims.TryGetValue(Tag(rule),out original) || !Object.Equals(original,rule.Value))
                            store.Forget(Journal,Tag(rule),rule.Value);
                    } catch { incomplete=true; }
                }
                foreach(var group in prior.GroupBy(r=>r.Path)) {
                    Dictionary<string,object> remaining,shown;
                    try {
                        remaining=store.Read(group.Key);
                        shown=store.Read(Journal);
                    } catch { incomplete=true;continue; }
                    foreach(var rule in group) {
                        if(remaining.ContainsKey(rule.Name))continue;
                        try {
                            string id=Tag(rule);
                            object stamp;
                            if(!shown.TryGetValue(id,out stamp))store.Add(Journal,id,rule.Previous);
                            else if(!Object.Equals(stamp,rule.Previous)) {incomplete=true;continue;}
                            store.Add(rule.Path,rule.Name,rule.Previous);
                        } catch { incomplete=true; }
                    }
                }
                if(incomplete)throw new InvalidOperationException(I18n.T("لم يكتمل تحديث القواعد. أعد فحص الحماية للتحقّق من الإعدادات."));
                throw;
            }
        }
    }
}
