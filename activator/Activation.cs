using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.Globalization;
using System.IO;
using System.Linq;
using System.Reflection;
using System.Security.Cryptography;
using System.Text;
using System.Text.RegularExpressions;
using System.Threading;
using System.Threading.Tasks;

namespace Sitr.Activation
{
    internal sealed class Target
    {
        internal string Serial, State, Model, Transport;
        // Optional display name of the selected Wi-Fi phone. Never used as an identifier.
        internal string WifiName;
        internal bool Ambiguous;
        internal bool Virtual { get { return Serial.StartsWith("emulator-", StringComparison.Ordinal); } }
        internal bool Ready { get { return !Ambiguous && State == "device" && Transport.Length > 0; } }
        internal string Label {
            get {
                string label = Model.Length == 0 ? (Virtual ? "Android Emulator" : "Android") : Model;
                return "\u2066" + label + "  ·  " + (Virtual ? Serial : Serial.Contains(":") || Serial.Contains("_adb-tls-") ? "Wi-Fi" : "…" + Serial.Substring(Math.Max(0, Serial.Length - 4))) + "\u2069";
            }
        }
        internal bool Same(Target t) {
            return t != null && Serial == t.Serial && Transport == t.Transport && Model == t.Model && t.Ready && Ready;
        }

        internal static List<Target> Parse(string output) {
            var result = new List<Target>();
            foreach (string line in output.Split('\n')) {
                Match m = Regex.Match(line.Trim(), @"^([a-zA-Z0-9_.-]{1,128})\s+(device|unauthorized|offline|recovery|sideload|bootloader|authorizing|connecting)\b(.*)$");
                if (!m.Success || m.Groups[1].Value.IndexOf("_adb-tls-", StringComparison.OrdinalIgnoreCase) >= 0) continue;
                string details = m.Groups[3].Value;
                result.Add(new Target {
                    Serial = m.Groups[1].Value, State = m.Groups[2].Value,
                    Model = Regex.Replace(Regex.Match(details, @"\bmodel:([a-zA-Z0-9_.-]{1,64})\b").Groups[1].Value, "_+", " ").Trim(),
                    Transport = Regex.Match(details, @"\btransport_id:([1-9][0-9]{0,15})\b").Groups[1].Value
                });
            }
            foreach (var g in result.Where(t => t.Ready).GroupBy(t => t.Transport))
                if (g.Count() > 1) throw new InvalidOperationException(I18n.T("التبس تحديد الجهاز. افصل الأجهزة الأخرى وأعد الفحص."));
            // ADB distinguishes transports, but the owner only sees the model and serial suffix.
            foreach (var group in result.GroupBy(t => t.Label, StringComparer.OrdinalIgnoreCase))
                if (group.Count() > 1) foreach (var t in group) t.Ambiguous = true;
            return result;
        }
    }

    internal sealed class Reply
    {
        internal int Code;
        internal string Text;
        internal Reply(int code, string text) { Code = code; Text = text.Trim(); }
        internal bool Ok { get { return Code == 0; } }
    }

    // Every device operation uses the particular transport selected by the user.
    // No command shell, raw output, account names or user-supplied command arguments.
    internal interface IBridge
    {
        List<Target> Devices();
        bool OnlyUsb(Target phone);
        Reply Send(Target phone, string command, int timeout);
    }

    internal sealed partial class Bridge : IBridge
    {
        private readonly string path;
        internal Bridge(string executable) { path = executable; }
        public List<Target> Devices() {
            Reply r = Run("devices -l", 18000);
            if (!r.Ok || !r.Text.Contains("List of devices attached"))
                throw new InvalidOperationException(I18n.T("تعذّر الاتصال. أغلق برامج إدارة الهاتف الأخرى وراجع أدوات Google."));
            return WithWirelessTargets(r.Text, Target.Parse(r.Text));
        }
        // A Windows USB device need not have a "usb:" path. Ask the ADB server to
        // select the unique USB transport independently, for this identity check only.
        // The actual operation is always pinned to the original transport ID.
        public bool OnlyUsb(Target phone) {
            if(HasWireless || phone==null || !phone.Ready || phone.Virtual)return false;
            var serial=Run("-d get-serialno",6000);
            if(!serial.Ok || serial.Text!=phone.Serial)return false;
            var listing=Run("devices -l",6000);
            return listing.Ok && !HasWireless && SingleTransport(phone,listing.Text);
        }
        internal static bool SingleTransport(Target phone,string listing) {
            // Count raw rows as well. The normal device picker hides Wi-Fi peers.
            var lines=listing.Split(new[]{'\r','\n'},StringSplitOptions.RemoveEmptyEntries);
            if(lines.Length!=2 || lines[0].Trim()!="List of devices attached")return false;
            var targets=Target.Parse(listing);
            return targets.Count==1 && !targets[0].Virtual && targets[0].Same(phone);
        }
        public Reply Send(Target phone, string command, int timeout) {
            if (phone == null || !phone.Ready || !Regex.IsMatch(phone.Transport, @"\A[1-9][0-9]{0,15}\z"))
                throw new InvalidOperationException(I18n.T("لم يكتمل اتصال الهاتف. افصله ثم وصّله وأعد الفحص."));
            var r = Run("-t " + phone.Transport + " " + command, timeout);
            if (!r.Ok && Regex.IsMatch(r.Text, @"(?i)(device offline|device unauthorized|device .*not found|no devices/emulators found|transport .*not found|error: closed|more than one device)"))
                throw new InvalidOperationException(I18n.T("تغيّر الجهاز أو انقطع الاتصال. أعد التوصيل والفحص."));
            return r;
        }
        private Reply Run(string args, int timeout, Action<StreamWriter> input=null) {
            if (!GoogleTools.Trusted(path)) throw new InvalidOperationException(I18n.T("تعذّر التحقق من أدوات Google. اختر نسخة رسمية من أدوات أندرويد."));
            var psi = new ProcessStartInfo(path, args) {
                UseShellExecute = false, CreateNoWindow = true, WorkingDirectory = Path.GetDirectoryName(path),
                RedirectStandardInput=input!=null, RedirectStandardOutput = true, RedirectStandardError = true,
                StandardOutputEncoding = Encoding.UTF8, StandardErrorEncoding = Encoding.UTF8
            };
            psi.EnvironmentVariables["PATH"] = Environment.SystemDirectory + ";" + Environment.GetFolderPath(Environment.SpecialFolder.Windows);
            foreach (string key in new[] { "ADB_SERVER_SOCKET","ANDROID_ADB_SERVER_ADDRESS","ANDROID_ADB_SERVER_PORT","ADB_SERVER_PORT","ANDROID_SERIAL","ADB_TRACE","ADB_VENDOR_KEYS" })
                psi.EnvironmentVariables.Remove(key);
            using (Process p = Process.Start(psi)) {
                var output = p.StandardOutput.ReadToEndAsync();
                var error = p.StandardError.ReadToEndAsync();
                if(input!=null) using(var writer=p.StandardInput) input(writer);
                if (!p.WaitForExit(timeout)) {
                    try { p.Kill(); } catch (InvalidOperationException) { }
                    throw new InvalidOperationException(I18n.T("تأخّر ردّ الهاتف. راجع طلب الإذن ثم أعد الفحص."));
                }
                if (!Task.WaitAll(new Task[] { output, error }, 4000))
                    throw new InvalidOperationException(I18n.T("تأخّرت أداة الاتصال. افحص حالة الهاتف مجددًا."));
                return new Reply(p.ExitCode, output.Result + (p.ExitCode != 0 ? "\n" + error.Result : ""));
            }
        }
    }

    internal enum SetupPage { About, Usb, Wifi }
    internal enum SetupJump { About, Developer, Wireless, Software, Manual }
    internal enum PackageState { Missing, Current, Older, Newer, Unrecognized, NotChecked }
    internal enum Plan { Blocked, Assign, Transfer, Managed }

    internal sealed class Inspection
    {
        internal Target Device;
        internal string Model, Release, BootId;
        internal int Api, Users = -1, Accounts = -1;
        internal bool Admin, Primary, SecureFolder, WorkProfile;
        internal bool FollowConfirmed;
        internal OwnerKind Owner;
        internal PackageState Package;
        internal string InstalledDigest, InstalledVersion;
        // Compare the filter generation only after identifying the exact APK.
        // A version reported by package manager is never an update credential.
        internal bool FilterUpdatePending { get {
            return (Package==PackageState.Current || Package==PackageState.Older) &&
                Activation.OlderPhoneFilter(InstalledDigest);
        } }
        internal bool FilterUpdateBundled { get {
            return FilterUpdatePending && Package==PackageState.Older && Activation.VersionCode>=FilterRelease.PhoneCode;
        } }
        internal readonly List<string> Problems = new List<string>();
        internal readonly List<string> Advisories = new List<string>();
        internal NetworkReview Network;
        internal Plan Route;
        internal bool EligibleUser { get { return Primary && Api >= 29; } }
        internal bool NeedsInstall { get { return Package == PackageState.Missing || Package == PackageState.Older; } }
        internal bool CheckVpn { get { return (Network & (NetworkReview.VpnUnknown | NetworkReview.AlwaysOn | NetworkReview.Lockdown | NetworkReview.VpnActive))!=0; } }
        internal bool CanOpenAccounts { get { return EligibleUser && Owner == OwnerKind.None && Accounts > 0; } }
        internal bool SameConsent(Inspection other) {
            return other != null && Device.Same(other.Device) && other.Route == Route && Route != Plan.Blocked
                && other.Model == Model && other.BootId == BootId && other.Package == Package
                && other.InstalledDigest == InstalledDigest
                && other.Owner == Owner && other.Api == Api && other.Release == Release && other.Network == Network;
        }
        internal void Decide() {
            Problems.Clear();
            Advisories.Clear();
            Network = NetworkReview.None;
            Route = Plan.Blocked;
            if (!EligibleUser) {
                Package = PackageState.NotChecked;
                Problems.Add(Api < 29 ? I18n.T("يحتاج سِتر إلى أندرويد 10 أو أحدث.") : I18n.T("انتقل إلى المستخدم الرئيسي ثم أعد الفحص."));
                return;
            }
            if (!Admin) Problems.Add(I18n.T("دعم الإدارة غير مؤكّد. راجع الشركة المصنّعة أو مسؤول العمل."));
            if (Package == PackageState.NotChecked) Problems.Add(I18n.T("لم تُفحص نسخة سِتر. أعد الفحص."));
            if (Package == PackageState.Newer)
                Problems.Add(I18n.T("إصدار الهاتف أعلى من إصدار المساعد. حدّث المساعد على الكمبيوتر. لن نثبّت إصدارًا أقدم."));
            if (Package == PackageState.Unrecognized)
                Problems.Add(I18n.T("لم نتمكّن من التحقّق من ملف التطبيق. استخدم أحدث مساعد رسمي واحتفظ بالتطبيق على الهاتف."));
            if (Owner == OwnerKind.Unknown)
                Problems.Add(I18n.T("تعذّر التحقق من المدير الحالي. أعد الفحص."));
            if (Owner == OwnerKind.Other)
                Problems.Add(I18n.T("راجع مسؤول الجهاز ولا تلغِ الإدارة الحالية."));
            if (Owner == OwnerKind.Sitr && Package == PackageState.Missing)
                Problems.Add(I18n.T("سِتر يدير الجهاز لكنه غير متاح لهذا المستخدم. راجع إعدادات الإدارة."));
            if (Owner == OwnerKind.None || Owner == OwnerKind.Other) {
                if (Users > 1) Problems.Add(SecureFolder
                    ? I18n.T("قد يكون الملف الإضافي هو المجلد الآمن. لا تحذفه، فقد تفقد محتوياته.")
                    : WorkProfile ? I18n.T("يبدو أن هناك ملف عمل. راجع الجهة التي تديره قبل أي تغيير.")
                    : I18n.T("يوجد مستخدم أو ملف إضافي. لا تحذف بياناته."));
            }
            if (Owner == OwnerKind.None) {
                if (Users < 1) Problems.Add(I18n.T("تعذّر عدّ المستخدمين. أعد الفحص من المستخدم الرئيسي."));
                if (Accounts < 0) Problems.Add(I18n.T("تعذّر التحقق من عدد الحسابات. أوقفنا التفعيل."));
                if (Accounts > 0) Problems.Add(I18n.T("قد تمنع الحسابات تعيين سِتر مديرًا. راجع المزامنة والاسترداد دون حذف حساب أو بيانات."));
            }
            if (Problems.Count != 0) return;
            Route = Owner == OwnerKind.Sitr ? Plan.Managed : Owner == OwnerKind.Andoff ? Plan.Transfer : Plan.Assign;
        }
    }

    [Flags]
    internal enum NetworkReview
    {
        None = 0, DnsUnknown = 1, DnsOff = 2, OtherDns = 4, SitrDns = 8,
        VpnUnknown = 16, VpnActive = 32, AlwaysOn = 64, Lockdown = 128
    }

    internal sealed class Outcome
    {
        internal Plan Route;
        internal bool Verified, Opened, Installed;
    }

    internal sealed partial class Activation
    {
        internal const string Component = "app.sitr.local/.AdminReceiver";
        internal const string Package = "app.sitr.local";
        internal static readonly string Version, Digest;
        internal static readonly int VersionCode;
        // Published v0.8.1 is an opt-in phone beta, never the installer for Android 10–13.
        // Only this exact signed APK speaks the same setup protocol as the bundled 0.8.0.
        private const string PhoneBeta081 = "FF55B69F9D7CCF471C9E707268FE92D69831039B8A99860AF047F62E2145AB4C";
        private static readonly Dictionary<string,string> Versions = new Dictionary<string,string>(StringComparer.Ordinal);
        private static readonly HashSet<string> OlderFilters = new HashSet<string>(StringComparer.Ordinal);
        internal static bool OlderPhoneFilter(string digest) {
            return digest!=null && OlderFilters.Contains(digest);
        }

        // The builder verifies the release certificate and embeds the ordered, append-only
        // history with the APK. Never load an allow-list (or arbitrary APK) from the desktop.
        static Activation() {
            using (var stream=Assembly.GetExecutingAssembly().GetManifestResourceStream("Sitr.releases"))
            using (var reader=new StreamReader(stream,Encoding.UTF8)) {
                string line;
                while ((line=reader.ReadLine())!=null) {
                    var fields=line.Split(',');
                    int code;
                    if(fields.Length!=3 || !Int32.TryParse(fields[0], NumberStyles.None, CultureInfo.InvariantCulture, out code)
                        || code<=VersionCode || !Regex.IsMatch(fields[1],@"\A[0-9]+\.[0-9]+\.[0-9]+\z")
                        || !Regex.IsMatch(fields[2],@"\A[A-F0-9]{64}\z"))
                        throw new InvalidDataException("Invalid Sitr release history");
                    VersionCode=code;
                    Version=fields[1];
                    Digest=fields[2];
                    Versions.Add(Digest,Version);
                    if(code<FilterRelease.PhoneCode) OlderFilters.Add(Digest);
                }
                if(VersionCode==0) throw new InvalidDataException("Missing Sitr release");
                if(VersionCode>=23 && FilterRelease.PhoneCode>24) OlderFilters.Add(PhoneBeta081);
            }
        }
        private static string Again { get { return I18n.T("تغيّرت حالة الجهاز. راجعه وأعد الفحص."); } }
        private readonly IBridge adb;
        internal Activation(IBridge bridge) { adb = bridge; }

        private void VerifyTarget(Target t) {
            if (!adb.Devices().Any(t.Same)) throw new InvalidOperationException(Again);
            Reply id = adb.Send(t, "get-serialno", 6000);
            if (!id.Ok || id.Text != t.Serial) throw new InvalidOperationException(Again);
        }
        private string Read(Target t, string cmd) {
            var r = adb.Send(t, "shell " + cmd, 12000);
            if (!r.Ok || r.Text.IndexOf("Permission Denial", StringComparison.OrdinalIgnoreCase) >= 0)
                throw new InvalidOperationException(I18n.T("تعذّرت قراءة حالة الهاتف. افتح القفل وراجع إذن التصحيح."));
            return r.Text;
        }
        private string BootSession(Target t) {
            var r = adb.Send(t, "shell cat /proc/sys/kernel/random/boot_id", 6000);
            if (r.Ok && Regex.IsMatch(r.Text, @"\A[a-fA-F0-9]{8}-(?:[a-fA-F0-9]{4}-){3}[a-fA-F0-9]{12}\z"))
                return r.Text;
            // Some builds deny shell access to procfs. Still require the same serial and transport.
            var count = adb.Send(t, "shell settings get global boot_count", 6000);
            if (count.Ok && Regex.IsMatch(count.Text, @"\A[0-9]{1,10}\z")) return "boot:" + count.Text;
            throw new InvalidOperationException(I18n.T("تعذّر تأكيد جلسة التشغيل. افتح القفل وأعد الفحص."));
        }
        private OwnerKind GetOwner(Target t) {
            var owners = adb.Send(t, "shell dpm list-owners", 12000);
            if (!owners.Ok && !Regex.IsMatch(owners.Text, "(?i)unknown (command|option)|unrecognized command|unsupported command"))
                return OwnerKind.Unknown;
            return AndroidFacts.Owner(owners.Text, Read(t, "dumpsys device_policy"));
        }
        // Cache only the verified immutable Android install path during read-only monitoring.
        // Consent, installation and assignment always re-hash the entire APK.
        private readonly Stopwatch lastHash=new Stopwatch();
        private string monitorPath, monitorHash;
        private Target monitorDevice;
        private PackageState GetPackage(Target t,bool monitor=false,Inspection detail=null) {
            string[] lines = Read(t, "pm list packages --user 0 " + Package).Split('\n');
            if (!lines.Any(s => s.Trim() == "package:" + Package)) {
                monitorPath=null;
                return lines.All(s => s.Trim().Length == 0 || s.StartsWith("package:app.sitr.local",StringComparison.Ordinal))
                    ? PackageState.Missing : PackageState.Unrecognized;
            }
            string path = Read(t, "pm path --user 0 " + Package);
            var m = Regex.Match(path, @"\Apackage:(/data/app/(?:[a-zA-Z0-9=~_-]+/)?app\.sitr\.local-[a-zA-Z0-9=_-]+/base\.apk)\z");
            if (!m.Success) { monitorPath=null; return PackageState.Unrecognized; }
            bool cached = monitor && monitorPath==path && t.Same(monitorDevice)
                && lastHash.IsRunning && lastHash.Elapsed<TimeSpan.FromMinutes(1);
            if(!cached) monitorPath=null;
            string hash = cached ? monitorHash :
                Regex.Match(Read(t, "sha256sum " + m.Groups[1].Value), @"\A[0-9a-fA-F]{64}(?=\s)").Value.ToUpperInvariant();
            string known;
            Versions.TryGetValue(hash,out known);
            bool compatibleBeta = hash == PhoneBeta081 && VersionCode == 23;
            if (compatibleBeta || (hash == PhoneBeta081 && VersionCode > 24)) known = "0.8.1";
            if(detail!=null) {
                detail.InstalledDigest=hash;
                detail.InstalledVersion=known;
            }
            if(known!=null) {
                if(monitor && !cached) {
                    monitorDevice=t;monitorPath=path;monitorHash=hash;lastHash.Restart();
                }
                return hash==Digest || compatibleBeta ? PackageState.Current : PackageState.Older;
            }
            // A reported version can explain a block. It never grants trust or triggers a write.
            if(hash.Length==64) {
                var reported=adb.Send(t,"shell pm list packages --user 0 --show-versioncode "+Package,12000);
                if(reported.Ok) {
                    var code=Regex.Match(reported.Text,@"(?m)^package:app\.sitr\.local[ \t]+versionCode:([0-9]+)\r?$");
                    long installed;
                    if(code.Success && Int64.TryParse(code.Groups[1].Value, NumberStyles.None, CultureInfo.InvariantCulture,out installed)
                        && installed>VersionCode) return PackageState.Newer;
                }
            }
            return PackageState.Unrecognized;
        }
        // Read only the package for a preview. Never start a status session, inspect
        // accounts or carry this result into installation as approval.
        internal Inspection VersionPreview(Target t) {
            VerifyTarget(t);
            var result=new Inspection {Device=t, BootId=BootSession(t), Package=PackageState.NotChecked};
            if(Read(t,"am get-current-user")!="0")return result;
            result.Package=GetPackage(t,true,result);
            CheckSession(result);
            return result;
        }
        internal Inspection RescanSelected(Inspection previous) {
            CheckSession(previous);
            var current=Scan(previous.Device);
            CheckSession(previous);
            if(current.BootId!=previous.BootId || current.Model!=previous.Model || !current.Primary)
                throw new InvalidOperationException(Again);
            return current;
        }
        internal Inspection VersionChange(Inspection previous) {
            var now=VersionPreview(previous.Device);
            if(now.Package==PackageState.NotChecked || now.BootId!=previous.BootId)
                throw new InvalidOperationException(Again);
            return now.Package==previous.Package && now.InstalledDigest==previous.InstalledDigest
                ? null : RescanSelected(previous);
        }
        private static string Name(string value) {
            string s = Regex.Replace(value, @"[^\p{L}\p{Nd} ._()+-]", "").Trim();
            return s.Substring(0, Math.Min(s.Length, 50));
        }
        // Project only transport names on Android. Never transfer the full connectivity dump,
        // which can contain addresses, Wi-Fi names, app IDs and lists of past requests.
        internal const string CurrentTransports = "shell \"dumpsys connectivity | " +
            "sed -n '/^[[:space:]]*Current Networks:/,/^[[:space:]]*Network Requests:/p' | " +
            "grep -E '^[[:space:]]*NetworkAgentInfo' | " +
            "grep -Eo 'NetworkAgentInfo|Transports:[[:space:]]*[A-Z0-9_|]+'\"";

        private string Setting(Target target, string name) {
            Reply reply = adb.Send(target,"shell settings --user 0 get " + name, 7000);
            return reply.Ok ? reply.Text : null;
        }
        private NetworkReview DnsSetting(Target target) {
            string mode = Setting(target, "global private_dns_mode");
            if (mode == "null") {
                mode = Setting(target, "global private_dns_default_mode");
                // A missing pair of settings can still mean Off on Samsung. Only the
                // owner app can check the effective mode before it requests consent.
                if (mode == "null") return NetworkReview.DnsUnknown;
            }
            if (mode == "opportunistic") return NetworkReview.None;
            if (mode == "off") return NetworkReview.DnsOff;
            if (mode != "hostname") return NetworkReview.DnsUnknown;
            string host = Setting(target, "global private_dns_specifier");
            // Android Private DNS takes a DoT hostname. This read is never proof of filtering.
            if (String.Equals(host,"family-filter-dns.cleanbrowsing.org",StringComparison.OrdinalIgnoreCase))
                return NetworkReview.SitrDns;
            return host != null && host != "null" && Regex.IsMatch(host, @"\A[A-Za-z0-9._-]{1,253}\z")
                ? NetworkReview.OtherDns : NetworkReview.DnsUnknown;
        }
        private NetworkReview VpnSettings(Target target) {
            NetworkReview state = NetworkReview.None;
            string app = Setting(target,"secure always_on_vpn_app");
            if (app != "null") state |= app != null && Regex.IsMatch(app,@"\A[A-Za-z_][A-Za-z0-9_]*(?:\.[A-Za-z_][A-Za-z0-9_]*)+\z")
                ? NetworkReview.AlwaysOn : NetworkReview.VpnUnknown;
            string lockMode = Setting(target,"secure always_on_vpn_lockdown");
            if (lockMode == "1") state |= NetworkReview.Lockdown;
            else if (lockMode != "0" && lockMode != "null") state |= NetworkReview.VpnUnknown;

            Reply reply = adb.Send(target,CurrentTransports,12000);
            if (!reply.Ok || reply.Text.Length == 0) return state | NetworkReview.VpnUnknown;
            // Require one transport field for each agent. OEM variations and missing records
            // are inconclusive, not confirmation that VPN is absent.
            string[] lines = reply.Text.Split('\n');
            for (int i=0; i<lines.Length; i+=2) {
                if (lines[i].Trim() != "NetworkAgentInfo" || i+1==lines.Length)
                    return state | NetworkReview.VpnUnknown;
                var m = Regex.Match(lines[i+1].Trim(), @"\ATransports:\s*([A-Z0-9_]+(?:\|[A-Z0-9_]+)*)\z");
                if (!m.Success) return state | NetworkReview.VpnUnknown;
                if (m.Groups[1].Value.Split('|').Contains("VPN")) state |= NetworkReview.VpnActive;
            }
            return state;
        }
        private void ReviewNetwork(Inspection report) {
            // DNS is only part of the stale-consent check. The owner app handles the
            // effective mode, setup and verification on the phone after local approval.
            VerifyTarget(report.Device);
            var state = report.Network = DnsSetting(report.Device) | VpnSettings(report.Device);
            if ((state & (NetworkReview.AlwaysOn | NetworkReview.Lockdown)) != 0)
                report.Advisories.Add(I18n.T("الهاتف مضبوط على VPN دائم قد يتجاوز الحجب. لن يغيّر سِتر إعدادات تطبيق آخر."));
            else if ((state & NetworkReview.VpnActive) != 0)
                report.Advisories.Add(I18n.T("اتصال VPN الحالي قد يتجاوز الحجب. افصله لفحص الشبكة العادية."));
            else if ((state & NetworkReview.VpnUnknown) != 0)
                report.Advisories.Add(I18n.T("تعذّر فحص اتصال VPN. قد يتجاوز الحجب إذا كان نشطًا."));
        }
        internal Inspection Scan(Target target) {
            VerifyTarget(target);
            var result = new Inspection { Device = target };
            if (Read(target,"getprop sys.boot_completed") != "1")
                throw new InvalidOperationException(I18n.T("انتظر اكتمال تشغيل الهاتف ثم افتح القفل."));
            result.BootId = BootSession(target);
            result.Model = Name(Read(target,"getprop ro.product.manufacturer") + " " + Read(target,"getprop ro.product.model"));
            result.Release = Name(Read(target,"getprop ro.build.version.release"));
            if (!int.TryParse(Read(target, "getprop ro.build.version.sdk"), out result.Api))
                throw new InvalidOperationException(I18n.T("تعذّر تحديد إصدار أندرويد."));
            result.Primary = Read(target,"am get-current-user") == "0";
            if (!result.EligibleUser) {
                result.Owner = OwnerKind.Unknown;
                result.Decide();
                return result;
            }
            result.Admin = Read(target, "pm list features").Split('\n').Any(l => l.Trim() == "feature:android.software.device_admin");
            result.Owner = GetOwner(target);
            if (result.Owner != OwnerKind.Sitr && result.Owner != OwnerKind.Andoff && result.Primary) {
                string users = Read(target, "pm list users");
                result.Users = AndroidFacts.UserCount(users);
                result.SecureFolder = AndroidFacts.HasSecureFolder(users);
                result.WorkProfile = AndroidFacts.HasWorkProfile(users);
                if (result.Owner == OwnerKind.None) {
                    // Filter on Android. Never transmit account emails or individual account entries.
                    Reply counts = adb.Send(target, "shell \"dumpsys account | grep -E '^[[:space:]]*Accounts:[[:space:]]*[0-9]+[[:space:]]*$'\"", 15000);
                    if (counts.Ok) result.Accounts = AndroidFacts.AccountCount(counts.Text);
                }
            }
            result.Package = GetPackage(target,false,result);
            result.Decide();
            if (result.Route == Plan.Assign || result.Route == Plan.Transfer) ReviewNetwork(result);
            return result;
        }

        // Ask only the system Settings package. A successful start may immediately
        // redirect to a disabled page, so return only the foreground Settings
        // component for user 0, never other applications or their activity dumps.
        internal const string SetupVisible = "shell \"dumpsys activity activities | " +
            "grep -E '(topResumedActivity|mResumedActivity).* u0 com[.]android[.]settings/' | " +
            "grep -Eo 'com[.]android[.]settings/[A-Za-z0-9_.$]+' | sort -u\"";

        internal SetupJump OpenSetup(Target phone, SetupPage page) {
            if(phone==null || !phone.Ready || phone.Virtual || !Enum.IsDefined(typeof(SetupPage),page))
                throw new InvalidOperationException(Again);
            VerifyTarget(phone);
            var session=new Inspection { Device=phone, BootId=BootSession(phone) };
            if(page==SetupPage.Wifi) {
                int api;
                if(!Int32.TryParse(Read(phone,"getprop ro.build.version.sdk"),out api) || api<30)
                    return SetupJump.Manual;
            }
            CheckSession(session);
            // USB and wireless debugging share the public developer settings action.
            string action=page==SetupPage.About?"DEVICE_INFO_SETTINGS":"APPLICATION_DEVELOPMENT_SETTINGS";
            var launched=adb.Send(phone,"shell am start --user 0 -W -a android.settings."+action+" -p com.android.settings",10000);
            if(!Opened(launched) || !Regex.IsMatch(launched.Text,@"(?m)^Status:[ \t]+ok[ \t]*\r?$") ||
               Regex.IsMatch(launched.Text,@"(?i)disabled|not enabled|not allowed|restricted|blocked"))
                return SetupJump.Manual;
            CheckSession(session);
            var visible=adb.Send(phone,SetupVisible,6000);
            CheckSession(session);
            if(!visible.Ok || !Regex.IsMatch(visible.Text,@"\Acom\.android\.settings/[A-Za-z0-9_.$]+\z") ||
               Regex.IsMatch(visible.Text,@"(?i)disabled|restricted|blocked"))return SetupJump.Manual;
            if(page==SetupPage.About) {
                if(Regex.IsMatch(visible.Text,"SoftwareInfo",RegexOptions.IgnoreCase))return SetupJump.Software;
                if(Regex.IsMatch(visible.Text,"DeviceInfo|AboutPhone|AboutDevice",RegexOptions.IgnoreCase))return SetupJump.About;
            } else {
                if(page==SetupPage.Wifi && Regex.IsMatch(visible.Text,"WirelessDebugging",RegexOptions.IgnoreCase))
                    return SetupJump.Wireless;
                if(Regex.IsMatch(visible.Text,"DevelopmentSettings|DeveloperOptions",RegexOptions.IgnoreCase))
                    return SetupJump.Developer;
            }
            return SetupJump.Manual;
        }

        internal void OpenAccounts(Inspection checkedPhone) {
            if (!checkedPhone.CanOpenAccounts) throw new InvalidOperationException(Again);
            VerifyTarget(checkedPhone.Device);
            if (BootSession(checkedPhone.Device) != checkedPhone.BootId || Read(checkedPhone.Device, "am get-current-user") != "0") throw new InvalidOperationException(Again);
            var r = adb.Send(checkedPhone.Device, "shell am start --user 0 -a android.settings.SYNC_SETTINGS", 12000);
            if (!Opened(r)) throw new InvalidOperationException(I18n.T("افتح الضبط في هاتفك وابحث عن «إدارة الحسابات» للاطلاع عليها فقط."));
        }
        private static bool Opened(Reply r) {
            return r.Ok && r.Text.Contains("Starting:") && !Regex.IsMatch(r.Text, @"(?i)error|exception|unable to resolve|denial");
        }

        internal static bool MatchesApk(Stream file) {
            using (var sha = SHA256.Create())
                return BitConverter.ToString(sha.ComputeHash(file)).Replace("-", "") == Digest;
        }
        private void Install(Target target) {
            string temp = Path.Combine(Path.GetTempPath(), "Sitr-" + Guid.NewGuid().ToString("N") + ".apk");
            bool created = false;
            try {
                using (var input = Assembly.GetExecutingAssembly().GetManifestResourceStream("Sitr.apk"))
                using (var file = new FileStream(temp, FileMode.CreateNew, FileAccess.Write, FileShare.None)) {
                    created = true;
                    if (input == null) throw new InvalidOperationException(I18n.T("ملف سِتر المضمّن مفقود."));
                    input.CopyTo(file);
                }
                using (var locked = new FileStream(temp, FileMode.Open, FileAccess.Read, FileShare.Read)) {
                    if (!MatchesApk(locked)) throw new InvalidOperationException(I18n.T("تعذّر التحقق من سلامة ملف سِتر. توقّف التثبيت."));
                    VerifyTarget(target);
                    var install = adb.Send(target, "install -r --user 0 \"" + temp + "\"", 120000);
                    if (!install.Ok || !Regex.IsMatch(install.Text, @"(?m)^\s*Success\s*$"))
                        throw new InvalidOperationException(InstallIssue(install.Text));
                }
            } finally {
                if (created) try { File.Delete(temp); } catch (IOException) { } catch (UnauthorizedAccessException) { }
            }
        }
        internal static string InstallIssue(string error) {
            if (error.Contains("VERSION_DOWNGRADE"))
                return I18n.T("إصدار الهاتف أحدث. حدّث المساعد على الكمبيوتر واحتفظ بالتطبيق على الهاتف.");
            if (error.Contains("UPDATE_INCOMPATIBLE") || error.Contains("INCONSISTENT_CERTIFICATES"))
                return I18n.T("التوقيع أو الإصدار مختلف. احتفظ بالتطبيق واستخدم مساعدًا متوافقًا.");
            if (error.Contains("INSUFFICIENT_STORAGE")) return I18n.T("المساحة المتاحة على الهاتف لا تكفي لتثبيت سِتر.");
            if (error.Contains("USER_RESTRICTED") || error.Contains("ABORTED") || error.Contains("BLOCKED"))
                return I18n.T("رفض الهاتف التثبيت. راجع طلب الإذن دون تعطيل وسائل الأمان.");
            return I18n.T("لم يتأكّد التثبيت. راجع الهاتف وأعد الفحص. لم نطلب تغيير الإدارة.");
        }
        internal static string OwnerIssue(string error) {
            if (Regex.IsMatch(error, "account", RegexOptions.IgnoreCase))
                return I18n.T("منعت الحسابات التفعيل. لا تحذفها أو تمسح بيانات التطبيقات.");
            if (Regex.IsMatch(error, "user[s ]|profile owner", RegexOptions.IgnoreCase))
                return I18n.T("راجع المستخدمين وملفات العمل دون حذف بيانات.");
            if (Regex.IsMatch(error, "already.*owner", RegexOptions.IgnoreCase))
                return I18n.T("يوجد مدير للجهاز بالفعل. أعد الفحص لمعرفة خيارات نقل الإدارة.");
            if (Regex.IsMatch(error, "already.*(set.up|provision)|setup.complete", RegexOptions.IgnoreCase))
                return I18n.T("منع أندرويد التفعيل بعد إعداد الجهاز. لا تُعد ضبط هاتفك.");
            return I18n.T("لم يؤكّد أندرويد ملكية سِتر. أعد الفحص قبل المحاولة مجددًا.");
        }
        internal Outcome Execute(Inspection approved, Action<string> progress) {
            if (approved == null || approved.Route == Plan.Blocked) throw new InvalidOperationException(Again);
            approved.FollowConfirmed=false;
            Target t = approved.Device;
            progress(I18n.T("نتحقّق من الجهاز المحدّد…"));
            var current = Scan(t);
            if (!approved.SameConsent(current)) throw new InvalidOperationException(Again);
            var result = new Outcome { Route = current.Route };
            if (approved.NeedsInstall) {
                progress((approved.Package==PackageState.Older?I18n.T("نحدّث سِتر إلى "):I18n.T("نثبّت سِتر "))+Version+"…");
                Install(t);
                result.Installed = true;
                current = Scan(t);
                if (current.Route != approved.Route || current.BootId != approved.BootId || current.Package != PackageState.Current
                    || current.InstalledDigest != Digest
                    || current.Network != approved.Network || current.Model != approved.Model || current.Api != approved.Api
                    || current.Release != approved.Release)
                    throw new InvalidOperationException(I18n.T("تغيّرت حالة الجهاز أو تعذّر التحقق من التطبيق. لم نطلب تغيير الإدارة."));
            }
            VerifyTarget(t);
            if (BootSession(t) != approved.BootId || Read(t,"am get-current-user") != "0") throw new InvalidOperationException(Again);
            if (current.Route == Plan.Assign) {
                progress(I18n.T("نطلب من أندرويد تعيين سِتر مالكًا للجهاز…"));
                var assign = adb.Send(t, "shell dpm set-device-owner " + Component, 45000);
                // Even a successful command is not proof of ownership.
                progress(I18n.T("نراجع سجلّ الإدارة في أندرويد…"));
                if (GetOwner(t) != OwnerKind.Sitr)
                    throw new InvalidOperationException(OwnerIssue(assign.Text));
            }
            VerifyTarget(t);
            var finalOwner = GetOwner(t);
            var finalPackage = new Inspection();
            if (finalOwner != (current.Route == Plan.Transfer ? OwnerKind.Andoff : OwnerKind.Sitr)
                    || BootSession(t) != approved.BootId || Read(t,"am get-current-user") != "0"
                    || GetPackage(t,false,finalPackage) != PackageState.Current
                    || finalPackage.InstalledDigest != current.InstalledDigest)
                throw new InvalidOperationException(Again);
            result.Verified = finalOwner == OwnerKind.Sitr;
            if(result.Verified) {
                // Only confirm a new assignment after both the OS and the APK were checked.
                // A missing status provider must never turn ownership into a claim of protection.
                try { StartStatus(approved, current.Route==Plan.Assign); }
                catch (InvalidOperationException) { /* The screen can retry read-only checks. */ }
                VerifyTarget(t);
            }
            progress(I18n.T("نفتح سِتر على الهاتف…"));
            try {
                result.Opened = Opened(adb.Send(t, "shell am start --user 0 -W -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -n app.sitr.local/.MainActivity", 15000));
            } catch (Exception) { result.Opened = false; }
            return result;
        }
    }
}

