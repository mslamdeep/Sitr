using System;
using System.Collections.Generic;
using System.Globalization;
using System.IO;
using System.Security.Cryptography;

namespace Sitr.Activation
{
    // The installer extracts the embedded release, but every Android command stays in Fake.
    internal static class ActivationTests
    {
        private const string Serial = "TESTPHONE";
        private const string Sitr = "app.sitr.local/.AdminReceiver";
        private const string Andoff = "app.plucky.dpc/.PluckyDAR";
        private const string Apk = "/data/app/~~Example_1==/app.sitr.local-Current_1==/base.apk";
        private const string Release045 = "E0C4DAC87A1DDB17B8F79F72792953564BD64E78E8E3E105899F257F3EE989B7";
        private const string Release046 = "F408C91AD784104D92E13975A947FB834EC664F6472046DB37B1013B214901DF";
        private const string Release047 = "80785C5971D4D82CFD4BA031C6B5BC0AC4F91041DF0F0BE55543236D0A834606";
        private const string Release050 = "CC912F059B0D3E1E2A502E8DA3B005F82AA23C57BB72773E31EDB74767448105";
        private const string Release051 = "E1E56C59F4A061B21F02F7741145BEF85F575727FE8ECD312500A5FD635741CE";
        private const string Release052 = "A1B5BB6C311943697C8A34DB6EED5C87EF7D09FE70BC06297C4BA79E15EAEA78";
        private const string Release053 = "ADCEF3D76C8D4191C1D96C7F7DC52DC2F71FEA9051BE01ECC56DD84DA866BA97";
        private const string Release060 = "8D7FE74BFD16E1A21CA1F12468BEA46D496EEEE83902B6B84748DAA6EC0348FA";
        private const string Release070 = "440A9451B3146DC4AEC1C964A45E52054631B26FCE96D17A30828599EE5F66D0";
        private const string DnsPass = "Row: 0 progress=v2_ready_locked_dns_pass";
        private const string Primary = "Users:\n  UserInfo{0:Owner:4c13} running";
        private const string CountOnly = "shell \"dumpsys account | grep -E '^[[:space:]]*Accounts:[[:space:]]*[0-9]+[[:space:]]*$'\"";

        private static void Check(bool condition, string test)
        {
            if (!condition) throw new Exception("Activation check failed: " + test);
        }

        private sealed class Fake : IBridge
        {
            internal string Transport = "17", Identity = Serial, Owner = "";
            internal string Counter = "3";
            internal string Boot = "00000000-0000-4000-8000-000000000001";
            internal string Users = Primary, Accounts = "Accounts: 0";
            internal string Paths = "package:" + Apk, Hash = Activation.Digest.ToLowerInvariant();
            internal string VersionInfo = "package:app.sitr.local versionCode:" + Activation.VersionCode.ToString(CultureInfo.InvariantCulture);
            internal bool Missing, RefuseInstall, IgnoreInstall, ArabicOwners;
            internal int Installs;
            internal string InstallPath;
            internal string CurrentUser = "0", Api = "36";
            internal string DnsMode = "opportunistic", DnsDefault = "null", DnsHost = "null";
            internal string Status = DnsPass;
            internal string WordStatus = "Row: 0 words=off";
            internal string VpnApp = "null", VpnLock = "0";
            internal string Transports = "NetworkAgentInfo\nTransports: WIFI";
            internal bool Connected = true, ApplyAssignment = true, ReconnectAfterRead, Ambiguous;
            internal int Assignments, Opens, AccountReads, HashReads, Unexpected, NetworkReads;
            internal int BeginReads, EndReads;
            internal bool OnlyPhone, Wireless, LoseUsb, ReplaceAfterEnd;
            internal int UsbWrites;
            internal string UsbSetting="1", UsbReadBack="0";
            internal string StartAck="Result: Bundle[{}]", EndAck="Result: Bundle[{}]";
            internal int RebuildOpens;
            internal string SetupResult="Starting: Intent\nStatus: ok", SetupScreen, LastSetup;
            internal Action<Fake> OnSetup;
            internal string RebuildResponse="Starting: Intent { act=app.sitr.local.REBUILD cmp=app.sitr.local/.MainActivity }\nStatus: ok\nActivity: app.sitr.local/.MainActivity\nComplete";

            public List<Target> Devices()
            {
                // Normally leave a second phone present. USB completion requires isolation.
                string devices = "List of devices attached\n";
                if(!OnlyPhone)devices+="ANOTHER device model:Other transport_id:25\n";
                if (Connected) devices += Serial + " device model:Test_Model transport_id:" + Transport + "\n";
                if (Ambiguous) devices += "SECONDHONE device model:Test_Model transport_id:19\n";
                return Target.Parse(devices);
            }

            public bool OnlyUsb(Target phone)
            {
                var list=Devices();
                return !Wireless && list.Count==1 && list[0].Same(phone) && Identity==phone.Serial;
            }

            public Reply Send(Target phone, string command, int timeout)
            {
                Check(Connected && phone.Serial == Serial && phone.Transport == Transport,
                    "command targeted a missing or different transport");
                const string install = "install -r --user 0 \"";
                if (command.StartsWith(install, StringComparison.Ordinal) && command.EndsWith("\"", StringComparison.Ordinal)) {
                    ++Installs;
                    InstallPath = command.Substring(install.Length, command.Length - install.Length - 1);
                    Check(InstallPath.IndexOf('"') < 0 && File.Exists(InstallPath), "single installer payload");
                    using (var stream = File.OpenRead(InstallPath))
                    using (var sha = SHA256.Create()) {
                        string bytes = BitConverter.ToString(sha.ComputeHash(stream)).Replace("-", "");
                        Check(stream.Length > 0 && bytes == Activation.Digest, "install only the embedded signed release");
                    }
                    if (RefuseInstall) return new Reply(1, "Failure [INSTALL_FAILED_USER_RESTRICTED]");
                    if (!IgnoreInstall) {
                        Missing = false;
                        Hash = Activation.Digest;
                        Paths = "package:" + Apk.Replace("Current_1","Replacement");
                    }
                    return Ok("Success");
                }
                switch (command)
                {
                    case "get-serialno": return Ok(Identity);
                    case "shell getprop sys.boot_completed": return Ok("1");
                    case "shell cat /proc/sys/kernel/random/boot_id": return Boot == null ? new Reply(1, "denied") : Ok(Boot);
                    case "shell settings get global boot_count": return Ok(Counter);
                    case "shell getprop ro.product.manufacturer": return Ok("Test");
                    case "shell getprop ro.product.model": return Ok("Model");
                    case "shell getprop ro.build.version.release": return Ok("16");
                    case "shell getprop ro.build.version.sdk": return Ok(Api);
                    case "shell am get-current-user": return Ok(CurrentUser);
                    case "shell settings --user 0 get global private_dns_mode": return Ok(DnsMode);
                    case "shell settings --user 0 get global private_dns_default_mode": return Ok(DnsDefault);
                    case "shell settings --user 0 get global private_dns_specifier": return Ok(DnsHost);
                    case "shell settings --user 0 get secure always_on_vpn_app": return Ok(VpnApp);
                    case "shell settings --user 0 get secure always_on_vpn_lockdown": return Ok(VpnLock);
                    case Activation.CurrentTransports:
                        ++NetworkReads;
                        return Transports == null ? new Reply(1,"denied") : Ok(Transports);
                    case "shell pm list features": return Ok("feature:android.software.device_admin");
                    case "shell dpm list-owners":
                        return Ok(Owner == "" ? "no owners" :
                            (ArabicOwners ? "١ owner:\nUser  ٠: admin=" : "1 owner:\nUser  0: admin=")
                            + Owner + ",DeviceOwner,Affiliated");
                    case "shell dumpsys device_policy":
                        return Ok("Current Device Policy Manager state:\n" +
                            (Owner == "" ? "" : "  Device Owner:\n    admin=ComponentInfo{" + Owner +
                            "}\n    package=" + Owner.Split('/')[0] + "\n    User ID: 0\n") +
                            "  Enabled Device Admins (User 0, provisioningState: 0):\n    mPasswordOwner=-1");
                    case "shell pm list users": return Ok(Users);
                    case CountOnly:
                        ++AccountReads;
                        return Ok(Accounts);
                    case "shell pm list packages --user 0 app.sitr.local": return Ok(Missing ? "" : "package:app.sitr.local");
                    case "shell pm list packages --user 0 --show-versioncode app.sitr.local": return Ok(VersionInfo);
                    case "shell pm path --user 0 app.sitr.local": return Ok(Paths);
                    case "shell sha256sum /data/app/~~Example_1==/app.sitr.local-Replacement==/base.apk":
                    case "shell sha256sum " + Apk:
                        ++HashReads;
                        if (ReconnectAfterRead) Transport = "93";
                        return Ok(Hash + "  " + command.Substring("shell sha256sum ".Length));
                    case "shell dpm set-device-owner " + Sitr:
                        ++Assignments;
                        if (ApplyAssignment) Owner = Sitr;
                        return Ok("Success: Device owner set to package " + Sitr);
                    case Activation.CallStatus+"guide_blocked":
                    case Activation.CallStatus+"guide": return Ok("Result: Bundle[{}]");
                    case "shell am start --user 0 -a android.settings.SYNC_SETTINGS":
                    case "shell am start --user 0 -a android.settings.USER_SETTINGS":
                    case "shell am start --user 0 -a android.settings.VPN_SETTINGS":
                        ++Opens; return Ok("Starting: Intent");
                    case "shell am start --user 0 -W -a android.settings.DEVICE_INFO_SETTINGS -p com.android.settings":
                    case "shell am start --user 0 -W -a android.settings.APPLICATION_DEVELOPMENT_SETTINGS -p com.android.settings":
                        ++Opens; LastSetup=command;
                        if(OnSetup!=null)OnSetup(this);
                        return SetupResult==null?new Reply(1,"not supported"):Ok(SetupResult);
                    case Activation.SetupVisible:
                        return SetupScreen==null?new Reply(1,""):Ok(SetupScreen);
                    case Activation.QueryStatus: return Ok(Status);
                    case Activation.QueryWords: return Ok(WordStatus);
                    case Activation.ReadUsb: return Ok(UsbSetting);
                    case Activation.CloseUsb:
                        Check(OnlyUsb(phone) && EndReads==1 && BeginReads==1 && ++UsbWrites==1,
                            "one USB write after ending an approved isolated session");
                        if(LoseUsb)throw new InvalidOperationException("transport closed");
                        return UsbReadBack==null?new Reply(1,"0"):Ok(UsbReadBack);
                    case "shell am start --user 0 -W --activity-single-top -a app.sitr.local.REBUILD -n app.sitr.local/.MainActivity":
                        ++RebuildOpens;
                        return Ok(RebuildResponse);
                    case Activation.CallStatus+"end":
                        ++EndReads;
                        if(ReplaceAfterEnd)Transport="84";
                        return Ok(EndAck);
                    case Activation.CallStatus+"assigned":
                    case Activation.CallStatus+"follow":
                        ++BeginReads;
                        Check(Owner==Sitr && command.EndsWith(Assignments==1?"assigned":"follow"), "verified origin");
                        return Ok(StartAck);
                    case "shell am start --user 0 -W -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -n app.sitr.local/.MainActivity":
                        ++Opens;
                        return Ok("Starting: Intent { cmp=app.sitr.local/.MainActivity }\nStatus: ok");
                    default:
                        ++Unexpected;
                        throw new Exception("Unexpected bridge command");
                }
            }

            private static Reply Ok(string message) { return new Reply(0, message); }
        }

        private static Inspection Inspect(Fake fake, Activation activation, Plan expected, bool needsInstall = false)
        {
            Inspection result = activation.Scan(fake.Devices()[1]);
            Check(result.Route == expected && result.NeedsInstall == needsInstall, "unexpected plan or install");
            Check(fake.Assignments == 0 && fake.Opens == 0 && fake.Installs == 0 && fake.Unexpected == 0, "scan must be read only");
            return result;
        }

        private static void Reject(Activation activation, Fake fake, Inspection approval, string name, int writes, int installs = 0)
        {
            bool rejected = false;
            try { activation.Execute(approval, delegate { }); }
            catch (InvalidOperationException) { rejected = true; }
            Check(rejected && fake.Assignments == writes && fake.Opens == 0 && fake.Unexpected == 0
                && fake.Installs == installs && fake.BeginReads == 0, name);
        }

        private static void Changed(string test, Action<Fake> change)
        {
            var fake = new Fake();
            var activation = new Activation(fake);
            Inspection approved = Inspect(fake, activation, Plan.Assign);
            change(fake);
            Reject(activation, fake, approved, test, 0);
        }

        private static void BlockedPackage(string test, Action<Fake> change)
        {
            var fake = new Fake();
            change(fake);
            var activation = new Activation(fake);
            Inspection blocked = Inspect(fake, activation, Plan.Blocked);
            Check(blocked.Package == PackageState.Unrecognized, test);
            Reject(activation, fake, blocked, test, 0);
        }

        private static void Complete(string owner, Plan expected, int writes, bool verified, Fake phone = null)
        {
            var fake = phone ?? new Fake { Owner = owner };
            var activation = new Activation(fake);
            Inspection approved = Inspect(fake, activation, expected);
            Check(approved.Package == PackageState.Current, "current installed package");
            Check(approved.Advisories.Count==0 && !approved.CheckVpn, "no manual DNS setup during enrollment");
            Outcome result = activation.Execute(approved, delegate { });
            Check(result.Route == expected && result.Verified == verified && result.Opened && !result.Installed,
                "wrong reported outcome for " + expected);
            Check(fake.Assignments == writes && fake.Opens == 1 && fake.Installs == 0 && fake.Unexpected == 0,
                "unexpected writes for " + expected);
            Check(fake.Owner == (verified ? Sitr : Andoff), "unexpected final owner");
            Check(fake.HashReads >= 3, "check the APK before consent, after consent and before launch");
            if (expected == Plan.Assign) Check(fake.AccountReads >= 2, "recheck account counts");
            Check(expected == Plan.Managed ? fake.NetworkReads == 0 : fake.NetworkReads >= 2, "network recheck scope");
        }

        private static void FilterReleaseChecks()
        {
            bool bundled=Activation.VersionCode>=FilterRelease.PhoneCode;
            var current=new Fake { Owner=Sitr };
            var latest=new Activation(current);
            var report=Inspect(current,latest,Plan.Managed);
            Check(report.FilterUpdatePending==!bundled && !report.FilterUpdateBundled && !report.NeedsInstall,
                "an older helper must never reinstall its own APK to update filters");
            Check(latest.ReadStatus(report,true).FilterUpdatePending==!bundled,
                "follow-up distinguishes bundled filter data from phone rule status");
            if(Activation.VersionCode>=23) {
                var previous = new List<string> {
                    "834E39F54A69064AA4054DC461F00F8B931E3309CA90F100120036E1CA614E7C",
                    "FF55B69F9D7CCF471C9E707268FE92D69831039B8A99860AF047F62E2145AB4C",
                    "A1ED88220CD0DCFAFD4A9E4BCB95DDA3BB3307E5731510C5B72868F79E96A54B"
                };
                if(Activation.VersionCode>=29)
                    previous.Add("C71C14926D6B6A38D78A194898BE4D48811C7E69F7636B106315D9DDBCD34FFF");
                foreach(string hash in previous) {
                    var phone=new Fake { Owner=Sitr, Hash=hash };
                    var engine=new Activation(phone);
                    var verified=engine.VersionPreview(phone.Devices()[1]);
                    Check(verified.FilterUpdatePending && verified.FilterUpdateBundled==bundled &&
                        AssistantWindow.PackageLabel(verified,false).Contains(AssistantWindow.PhoneFilterLabel(bundled)),
                        "recognized phone releases show the filter offer during preview");
                    Check(phone.Installs==0 && phone.BeginReads==0 && phone.AccountReads==0,
                        "filter preview must not write, inspect accounts or start status monitoring");
                    if(bundled) {
                        var review=Inspect(phone,engine,Plan.Managed,true);
                        Check(review.NeedsInstall && review.FilterUpdateBundled, "offer the new signed filter package");
                        var result=engine.Execute(review,delegate {});
                        var after=engine.ReadStatus(review,true);
                        Check(result.Installed && phone.Installs==1 && after.Installed && !after.FilterUpdatePending,
                            "clear update only after verifying the new package");
                    }
                }
            }
            foreach(var phone in new[] { new Fake {Missing=true}, new Fake {Hash=new string('A',64),
                VersionInfo="package:app.sitr.local versionCode:23"} }) {
                var preview=new Activation(phone).VersionPreview(phone.Devices()[1]);
                Check(!preview.FilterUpdatePending && !preview.FilterUpdateBundled,
                    "missing or untrusted apps are never filter update candidates");
            }
        }

        private static void ReleaseChecks()
        {
            Check(Activation.VersionCode > 0 && !String.IsNullOrWhiteSpace(Activation.Version),
                "embedded release metadata");
            FilterReleaseChecks();
            if (Activation.VersionCode == 23) {
                var beta = new Fake {Hash="FF55B69F9D7CCF471C9E707268FE92D69831039B8A99860AF047F62E2145AB4C",
                    VersionInfo="package:app.sitr.local versionCode:24"};
                var assistant = new Activation(beta);
                var initial = Inspect(beta,assistant,Plan.Assign);
                Check(initial.Package==PackageState.Current && !initial.NeedsInstall &&
                    initial.InstalledVersion=="0.8.1" && AssistantWindow.PackageLabel(initial,false).Contains("0.8.1"),
                    "approved phone beta shows its own version without a downgrade");
                Complete("", Plan.Assign, 1, true, beta);
                var follow = assistant.ReadStatus(initial,true);
                Check(follow.Installed && follow.InstalledVersion=="0.8.1" && beta.Installs==0,
                    "follow-up keeps the verified beta");
                var exchanged=new Fake {Owner=Sitr, Hash=beta.Hash};
                var second=new Activation(exchanged);
                var reviewBeta=Inspect(exchanged,second,Plan.Managed);
                exchanged.Hash=Activation.Digest;
                Reject(second,exchanged,reviewBeta,"different trusted APK requires another review",0);
            }
            var old = new Fake { Owner = Sitr, Api = "29", Hash = Release046 };
            var update = new Activation(old);
            var consent = Inspect(old, update, Plan.Managed, true);
            Check(consent.Package == PackageState.Older && consent.InstalledVersion == "0.4.6"
                && consent.InstalledDigest == Release046, "0.4.6 on managed Samsung needs an update");
            Outcome result = update.Execute(consent, delegate { });
            Check(result.Installed && result.Verified && result.Opened && result.Route == Plan.Managed
                && old.Installs == 1 && old.Assignments == 0 && old.Opens == 1 && old.Hash == Activation.Digest
                && old.HashReads >= 4 && old.Owner == Sitr && !File.Exists(old.InstallPath),
                "upgrade once, verify bytes after install, keep ownership and remove extracted APK");
            var same = update.Scan(old.Devices()[1]);
            Check(same.Package == PackageState.Current && !same.NeedsInstall && same.InstalledVersion == Activation.Version
                && same.InstalledDigest == Activation.Digest, "rescan after upgrade");
            result = update.Execute(same, delegate { });
            Check(result.Verified && !result.Installed && old.Installs == 1 && old.Assignments == 0,
                "current managed app must not be installed or assigned again");

            if (Activation.VersionCode > 11) {
                var legacy = new Fake {Owner=Sitr, Api="29", Hash=Release047, VpnApp=Activation.Package,
                    VpnLock="1", Status="Row: 0 progress=v2_ready_legacy_vpn_unknown"};
                var migration = new Activation(legacy);
                var before = Inspect(legacy, migration, Plan.Managed, true);
                Check(before.Package==PackageState.Older && before.InstalledVersion=="0.4.7", "upgrade former VPN release in place");
                var migrated = migration.Execute(before, delegate {});
                var status = migration.ReadStatus(before,true);
                Check(migrated.Installed && migrated.Opened && migrated.Verified && legacy.Owner==Sitr &&
                    legacy.Assignments==0 && legacy.Installs==1 && legacy.Unexpected==0 && legacy.NetworkReads==0 &&
                    status.Received && status.Policy=="legacy" && !status.Protected,
                    "updating a managed phone cannot itself unlock an old VPN or count as DNS success");
                legacy.Status="Row: 0 progress=v2_ready_busy_down_testing";
                status=migration.ReadStatus(before,false);
                Check(status.Received && !status.Protected && status.Policy=="busy","authenticated transition is not protection");
                legacy.Status=DnsPass;
                Check(migration.ReadStatus(before,false).Protected,"phone confirms active DNS and actual probe");
                legacy.Status="Row: 0 progress=v2_ready_locked_vpn_pass";
                status=migration.ReadStatus(before,false);
                Check(status.Received && status.Route=="vpn" && status.Probe=="unknown" && !status.Protected,
                    "external VPN invalidates prior DNS success immediately");
            }

            if (Activation.VersionCode > 12) {
                var prior=new Fake { Owner=Sitr, Api="29", Hash=Release050, Status="Row: 0 progress=v2_ready_repair_down_unknown" };
                var upgrade=new Activation(prior);
                var before=Inspect(prior,upgrade,Plan.Managed,true);
                Check(before.InstalledVersion=="0.5.0","existing DNS-only release recognized");
                var applied=upgrade.Execute(before,delegate {});
                var reading=upgrade.ReadStatus(before,false);
                Check(applied.Installed && applied.Verified && !reading.Protected && reading.CanRebuild &&
                    prior.RebuildOpens==0 && prior.Installs==1 && prior.Assignments==0,"upgrade keeps the owner; repair stays opt-in");
                Check(upgrade.OpenRebuild(before,reading,()=>true) && prior.RebuildOpens==1 && prior.BeginReads==1 &&
                    prior.Assignments==0 && prior.Installs==1 && prior.Unexpected==0,
                    "the repair button requests phone confirmation only");
            }

            if (Activation.VersionCode > 13) {
                var prior=new Fake {Owner=Sitr, Api="29", Hash=Release051, Status=DnsPass};
                var upgrade=new Activation(prior);
                var before=Inspect(prior,upgrade,Plan.Managed,true);
                Check(before.InstalledVersion=="0.5.1" && !upgrade.ReadStatus(before,true).Protected,
                    "a successful older DNS check cannot verify the Family release");
                prior.Status="Row: 0 progress=v2_ready_repair_down_unknown";
                var applied=upgrade.Execute(before,delegate {});
                var pending=upgrade.ReadStatus(before,true);
                Check(applied.Installed && applied.Verified && pending.CanRebuild && !pending.Protected &&
                    prior.Owner==Sitr && prior.Assignments==0 && prior.RebuildOpens==0,
                    "Family upgrade preserves ownership and waits for local confirmation");
                prior.Status=DnsPass;
                Check(upgrade.ReadStatus(before,false).Protected,"verified Family release and fresh phone check");
            }

            if (Activation.VersionCode > 14) {
                var prior = new Fake { Owner=Sitr, Api="36", Hash=Release052, Status=DnsPass, ArabicOwners=true };
                var upgrade = new Activation(prior);
                var before = Inspect(prior, upgrade, Plan.Managed, true);
                Check(before.InstalledVersion=="0.5.2" && before.NeedsInstall, "offer upgrade on Arabic Samsung");
                var applied = upgrade.Execute(before, delegate {});
                Check(applied.Installed && applied.Verified && prior.Installs==1 && prior.Owner==Sitr
                    && prior.Assignments==0 && prior.AccountReads==0 && prior.RebuildOpens==0 && prior.Unexpected==0,
                    "update the existing APK without re-enrollment or forcing a protection rebuild");
            }

            if (Activation.VersionCode > 16) {
                var prior = new Fake { Owner=Sitr, Api="36", Hash=Release060, Status=DnsPass, ArabicOwners=true };
                var upgrade = new Activation(prior);
                var before = Inspect(prior, upgrade, Plan.Managed, true);
                Check(before.InstalledVersion=="0.6.0" && before.NeedsInstall, "offer upgrade from 0.6.0");
                var applied = upgrade.Execute(before, delegate {});
                Check(applied.Installed && applied.Verified && prior.Owner==Sitr && prior.Installs==1
                    && prior.Assignments==0 && prior.RebuildOpens==0 && prior.Unexpected==0,
                    "update 0.6.0 in place and leave optional protection changes to the phone");
            }

            if (Activation.VersionCode > 17) {
                var prior = new Fake { Owner=Sitr, Api="36", Hash=Release070, Status=DnsPass, ArabicOwners=true };
                var upgrade = new Activation(prior);
                var before = Inspect(prior,upgrade,Plan.Managed,true);
                Check(before.InstalledVersion=="0.7.0" && before.NeedsInstall,"offer upgrade from 0.7.0");
                var applied = upgrade.Execute(before,delegate {});
                Check(applied.Verified && prior.Installs==1 && prior.Owner==Sitr && prior.Assignments==0 &&
                    prior.RebuildOpens==0 && prior.Unexpected==0, "preserve existing device owner on browser upgrade");
            }
            var fresh = new Fake { Missing = true };
            var install = new Activation(fresh);
            consent = Inspect(fresh, install, Plan.Assign, true);
            Check(consent.Package == PackageState.Missing, "missing package offered after inspection");
            result = install.Execute(consent, delegate { });
            Check(result.Installed && result.Verified && result.Opened && fresh.Installs == 1
                && fresh.Assignments == 1 && fresh.HashReads >= 2 && !File.Exists(fresh.InstallPath),
                "first install uses the exact payload and checks the package after installation");

            foreach (bool refused in new[] { true, false }) {
                var failure = new Fake { Hash = Release045, RefuseInstall = refused, IgnoreInstall = !refused };
                var attempt = new Activation(failure);
                consent = Inspect(failure, attempt, Plan.Assign, true);
                Reject(attempt, failure, consent, refused ? "install denied" : "success without a changed hash", 0, 1);
                Check(failure.Hash == Release045 && !File.Exists(failure.InstallPath),
                    "clean installer after failure without proceeding to management");
            }

            var swapped = new Fake { Owner = Sitr, Hash = Release045 };
            var changing = new Activation(swapped);
            consent = Inspect(swapped, changing, Plan.Managed, true);
            Check(consent.Package == PackageState.Older, "0.4.5 recognized as an eligible update");
            swapped.Hash = Release046;
            Reject(changing, swapped, consent, "a different older APK cannot reuse prior consent", 0);

            string higher = ((long)Activation.VersionCode + 1).ToString(CultureInfo.InvariantCulture);
            var newer = new Fake { Owner = Sitr, Hash = new string('a', 64),
                VersionInfo = "package:app.sitr.local versionCode:" + higher };
            var guarded = new Activation(newer);
            var blocked = Inspect(newer, guarded, Plan.Blocked);
            Check(blocked.Package == PackageState.Newer, "newer phone version is not a downgrade candidate");
            Reject(guarded, newer, blocked, "never trust or replace an unverified newer build", 0);
            foreach (string info in new[] { "", "package:app.sitr.local versionCode:1",
                "package:app.sitr.local.test versionCode:" + higher, "package:app.sitr.local versionCode:invalid" }) {
                BlockedPackage("unknown package cannot be authenticated by reported version", f => {
                    f.Hash = new string('b', 64);
                    f.VersionInfo = info;
                });
            }
        }

        private static void BackgroundVersionChecks()
        {
            var phone = new Fake { Owner=Sitr, Hash=Release052, ArabicOwners=true };
            var reader = new Activation(phone);
            var selected = phone.Devices()[1];
            var preview = reader.VersionPreview(selected);
            string label = AssistantWindow.PackageLabel(preview,false);
            Check(preview.Package==PackageState.Older && label.Contains("0.5.2") &&
                label.Contains(Activation.Version) && preview.Route==Plan.Blocked,
                "preview reports both versions without authorizing an install");
            var cached = reader.VersionPreview(selected);
            Check(cached.InstalledVersion=="0.5.2" && cached.InstalledDigest==Release052 && phone.HashReads==1,
                "unchanged known APK keeps its version during automatic checks");
            var review = Inspect(phone,reader,Plan.Managed,true);
            Check(reader.VersionChange(review)==null, "no page replacement for an unchanged version");
            phone.Paths="package:"+Apk.Replace("Current_1","Replacement");
            phone.Hash=Release053;
            var other = reader.VersionChange(review);
            Check(other!=null && other.Package==PackageState.Older && other.InstalledVersion=="0.5.3" &&
                !review.SameConsent(other), "newly installed older build gets its own update offer");
            phone.Paths="package:"+Apk;
            phone.Hash=Activation.Digest;
            var current=reader.VersionChange(other);
            Check(current!=null && current.Package==PackageState.Current && !current.NeedsInstall &&
                !other.SameConsent(current), "withdraw the offer after an external update");
            phone.Hash=new string('A',64);
            phone.Paths="package:"+Apk.Replace("Current_1","Replacement");
            phone.VersionInfo="package:app.sitr.local versionCode:"+
                (Activation.VersionCode+1).ToString(CultureInfo.InvariantCulture);
            var newer=reader.VersionChange(current);
            Check(newer.Package==PackageState.Newer && newer.Route==Plan.Blocked && !newer.NeedsInstall,
                "a newer phone build cannot be overwritten during monitoring");
            phone.VersionInfo="package:app.sitr.local versionCode:1";
            var unknown=reader.VersionChange(newer);
            Check(unknown.Package==PackageState.Unrecognized && !unknown.NeedsInstall,
                "a claimed lower build number is insufficient for an offer");
            phone.CurrentUser="10";
            Check(reader.VersionPreview(selected).Package==PackageState.NotChecked,"no preview outside primary user");
            phone.CurrentUser="0";
            phone.Transport="51";
            bool rejected=false;
            try { reader.VersionChange(current); } catch(InvalidOperationException) { rejected=true; }
            Check(rejected && phone.Opens==0 && phone.AccountReads==0 && phone.Assignments==0 &&
                phone.Installs==0 && phone.BeginReads==0 && phone.Unexpected==0,
                "read-only monitoring cannot transfer approval or start a session");
        }

        private static void GuidanceChecks() {
            foreach(var state in new[]{"unauthorized","authorizing","offline","device","connecting"}) {
                var phone=Target.Parse("PHONE "+state+" model:Test transport_id:17")[0];
                Check(AssistantWindow.WaitingForUsbPermission(phone)==(state=="unauthorized" || state=="authorizing"),
                    "only genuine pending USB requests prompt for permission");
                phone.Ambiguous=true;
                Check(!AssistantWindow.WaitingForUsbPermission(phone),"no permission prompt for ambiguous transport");
            }
            Check(!AssistantWindow.WaitingForUsbPermission(Target.Parse("emulator-5576 unauthorized transport_id:1")[0]),
                "no USB prompt for an emulator");
            var issue=new Inspection { Primary=true, Api=35, Admin=true, Owner=OwnerKind.None,
                Package=PackageState.Missing, Accounts=1, Users=1 };
            issue.Decide();
            Check(AssistantWindow.BlockedAction(issue)==PhoneRecovery.Accounts,"show account review before retry");
            issue.Users=2;issue.Decide();
            Check(AssistantWindow.BlockedAction(issue)==PhoneRecovery.Users,"review extra users without removing profiles");
            issue.Owner=OwnerKind.Other;issue.Decide();
            Check(AssistantWindow.BlockedAction(issue)==PhoneRecovery.Rescan,"never steer managed phones to change accounts");
            issue.Owner=OwnerKind.None;issue.Package=PackageState.Newer;issue.Decide();
            Check(AssistantWindow.BlockedAction(issue)==PhoneRecovery.UpdateAssistant,"newer APK leads to the Windows site");
            issue.Primary=false;issue.Decide();
            Check(AssistantWindow.BlockedAction(issue)==PhoneRecovery.Rescan,"no update or account prompts outside main user");
        }

        private static void ReviewNetworkAndEligibility()
        {
            GuidanceChecks();
            var targets = Target.Parse("A1123 device model:Test__Model transport_id:4\n" +
                "B1123 device model:test_model transport_id:5\nC1123 device model:Other transport_id:6\n" +
                "D1124 device model:Test_Model transport_id:7");
            Check(targets.Count==4 && !targets[0].Ready && !targets[1].Ready && targets[0].Ambiguous &&
                targets[1].Ambiguous && targets[2].Ready && targets[3].Ready, "visually ambiguous phone labels");
            foreach (var phone in new[] { new Fake { Api = "28" }, new Fake { CurrentUser = "10" } }) {
                var blocked = Inspect(phone, new Activation(phone), Plan.Blocked);
                Check(!blocked.EligibleUser && blocked.Package == PackageState.NotChecked &&
                    blocked.Problems.Count==1 && !blocked.CanOpenAccounts && phone.NetworkReads==0 &&
                    phone.AccountReads==0 && phone.HashReads==0, "only the primary eligibility blocker");
            }

            var active = new Fake { DnsMode="off", Transports="NetworkAgentInfo\nTransports: CELLULAR\nNetworkAgentInfo\nTransports: WIFI|VPN" };
            var review = Inspect(active, new Activation(active), Plan.Assign);
            Check(review.Advisories.Count==1 && review.CheckVpn && review.Network == (NetworkReview.DnsOff | NetworkReview.VpnActive), "only active VPN requires attention");
            var other = new Fake { DnsMode="hostname", DnsHost="dns.example", VpnApp="org.example.client", VpnLock="1" };
            review = Inspect(other, new Activation(other), Plan.Assign);
            Check(review.Advisories.Count==1 && review.CheckVpn && review.Network==(NetworkReview.AlwaysOn | NetworkReview.Lockdown | NetworkReview.OtherDns),
                "strict foreign resolver and always-on VPN");
            Check(!String.Join(" ",review.Advisories).Contains("example"), "do not publish resolver or package names");
            var known = new Fake { Owner=Andoff, DnsMode="hostname", DnsHost="FAMILY-FILTER-DNS.CLEANBROWSING.ORG" };
            review = Inspect(known, new Activation(known), Plan.Transfer);
            Check(review.Advisories.Count==0 && review.Network==NetworkReview.SitrDns, "case-insensitive Family hostname");
            foreach(string setting in new[]{"https://doh.cleanbrowsing.org/doh/family-filter/",
                    "185.228.168.168", "family-filter-dns.cleanbrowsing.org.example", "other-filter-dns.cleanbrowsing.org"}) {
                var wrong=new Fake {DnsMode="hostname", DnsHost=setting};
                Check((Inspect(wrong,new Activation(wrong),Plan.Assign).Network & NetworkReview.SitrDns)==0,
                    "Android Private DNS requires the exact Family DoT hostname");
            }
            var own = new Fake { Owner=Sitr, VpnApp=Activation.Package, VpnLock="1", Transports="NetworkAgentInfo\nTransports: VPN" };
            review = Inspect(own, new Activation(own), Plan.Managed);
            Check(review.Advisories.Count==0 && own.NetworkReads==0, "do not warn on managed Sitr");
            var defaults = new Fake { DnsMode="null", DnsDefault="off" };
            review = Inspect(defaults, new Activation(defaults), Plan.Assign);
            Check(review.Network==NetworkReview.DnsOff && review.Advisories.Count==0, "default DNS setting when no override");
            var samsung = new Fake { Api="29", DnsMode="null", DnsDefault="null" };
            review = Inspect(samsung, new Activation(samsung), Plan.Assign);
            Check(review.Network==NetworkReview.DnsUnknown && review.Advisories.Count==0
                && samsung.Opens==0 && samsung.Assignments==0, "missing OEM defaults handled on phone");
            foreach(var device in new [] {samsung, defaults, new Fake {DnsMode="off"}, new Fake {DnsMode="hostname", DnsHost="other.example"},
                new Fake {DnsMode="Permission Denial"}})
                Complete("",Plan.Assign,1,true,device);
            var automatic = new Fake { DnsMode="null", DnsDefault="opportunistic" };
            review = Inspect(automatic, new Activation(automatic), Plan.Assign);
            Check(review.Network==NetworkReview.None && review.Advisories.Count==0, "explicit automatic default");
            var unknown = new Fake { DnsMode="Permission Denial", Transports=null };
            review = Inspect(unknown, new Activation(unknown), Plan.Assign);
            Check(review.Advisories.Count==1 && review.CheckVpn && review.Network==(NetworkReview.VpnUnknown | NetworkReview.DnsUnknown),
                "unreadable settings are inconclusive");
            var broken = new Fake { Transports = "NetworkAgentInfo\nTransports: WIFI\nNetworkAgentInfo" };
            review = Inspect(broken, new Activation(broken), Plan.Assign);
            Check(review.Network==NetworkReview.VpnUnknown, "missing agent transports");
        }


        private static void StatusChecks()
        {
            var snapshot=new SetupReading { Connected=true, Installed=true, Owner=true };
            const string ok=DnsPass;
            Check(Activation.QueryStatus.EndsWith("content://app.sitr.local.setup/v2",StringComparison.Ordinal)
                && Activation.CallStatus.Contains("content://app.sitr.local.setup/v2 --method "), "same v2 provider for status and consent");
            foreach(string bad in new [] {
                "Row: 0 progress=unavailable", "Row: 0 progress=not_owner",
                "v2_ready_locked_dns_pass", ok+"\n"+ok, ok+" invalid",
                "Row:\n0 progress=v2_ready_locked_dns_pass","Row: 0 progress=v1_ready_locked_up_pass",
                "Row: 0 progress=v1_ready_locked_dns_pass","Row: 0 progress=v2_ready_locked_up_pass",
                "Row: 0 progress=v2_ready_locked_dns_bypass", "Row: 0 progress=v2_ready_locked_dns_fail",
                "Row: 0 progress=v2_ready_locked_dns_testing", "Row: 0 progress=v2_ready_locked_dns_unknown"
            }) {
                snapshot.Parse(new Reply(0,ok));
                Check(snapshot.Protected,"complete live check");
                snapshot.Parse(new Reply(0,bad));
                Check(!snapshot.Protected,"do not carry prior success to missing or partial state");
            }
            snapshot.Parse(new Reply(0,"Row: 0 progress=v1_ready_locked_up_pass"));
            Check(!snapshot.Received, "a legacy tunnel response never establishes a v2 session");
            foreach (string pin in new [] {"ready","legacy","none","unknown"})
            foreach (string policy in new [] {"locked","off","partial","inherited","legacy","oldvpn","repair","busy"})
            foreach (string route in new [] {"dns","vpn","down"}) {
                snapshot.Parse(new Reply(0,"Row: 0 progress=v2_"+pin+"_"+policy+"_"+route+"_pass"));
                bool expected=pin=="ready" && policy=="locked" && route=="dns";
                Check(snapshot.Received && snapshot.Protected==expected && (snapshot.Probe=="pass")==expected,
                    "all status fields must independently support DNS success");
                Check(snapshot.CanRebuild==((pin=="ready" || pin=="legacy") && policy!="off" &&
                    policy!="inherited" && policy!="busy"),"rebuild is available only with existing PIN and own configuration");
            }
            snapshot.Parse(new Reply(1,ok));
            Check(!snapshot.Received && !snapshot.Protected,"failed query");
            snapshot.Parse(new Reply(0,ok));
            snapshot.Connected=false;
            Check(!snapshot.Protected,"connection lost");
            snapshot.Connected=true;snapshot.Owner=false;
            Check(!snapshot.Protected,"lost ownership");
            snapshot.Owner=true;snapshot.Installed=false;
            Check(!snapshot.Protected,"unverified package");

            var fake=new Fake {Owner=Sitr};
            var monitor=new Activation(fake);
            Inspection approved=Inspect(fake,monitor,Plan.Managed);
            int baseline=fake.HashReads;
            var first=monitor.ReadStatus(approved,false);
            Check(first.Protected && first.Words=="off" && !first.WordUpdatePending,"DNS can work while word filtering is off");
            Check(first.ReadyToFinish && !first.SitesAndRulesReady && first.CoverageTitle(true)==DesktopText.SitesOnly,
                "closing USB for site blocking alone must never imply word filtering");
            Check(monitor.ReadStatus(approved,false).SameStatus(first) && fake.HashReads==baseline+1,
                "unchanged status needs no redraw or repeated hash");
            fake.WordStatus="Row: 0 words=update";
            var updated=monitor.ReadStatus(approved,false);
            Check(updated.WordUpdatePending && !updated.SameStatus(first) && !updated.ReadyToFinish,
                "word update visible independently");
            fake.WordStatus="Row: 0 words=current";
            var saved=monitor.ReadStatus(approved,false);
            Check(!saved.WordUpdatePending && saved.ReadyToFinish && !saved.SameStatus(updated),
                "saved browser rules clear the update independently");
            Check(saved.SitesAndRulesReady && saved.CoverageTitle(true)==I18n.T("اكتمل إعداد الهاتف") &&
                saved.CoverageTitle(false)!=saved.CoverageTitle(true),"complete title requires confirmed USB state");
            saved.FilterUpdatePending=true;
            Check(!saved.SitesAndRulesReady,"a stale filter is not complete");
            saved.FilterUpdatePending=false;
            fake.WordStatus="Row: 0 words=partial";
            var partial=monitor.ReadStatus(approved,false);
            Check(partial.Protected && partial.Words=="partial" && !partial.ReadyToFinish &&
                !partial.SameStatus(saved),"partial browser coverage needs review");
            Check(!partial.SitesAndRulesReady && partial.CoverageTitle(true)==I18n.T("راجع فلتر الكلمات"),
                "partial word status needs attention even if a cable is unplugged");
            fake.WordStatus="Row: 0 words=current unexpected";
            Check(monitor.ReadStatus(approved,false).Words==null,"unknown status must not be displayed");
            fake.Status="Row: 0 progress=unavailable";
            var gap=monitor.ReadStatus(approved,false);
            Check(!gap.SameStatus(first) && !gap.Protected,"a missing reading clears the old success");
            fake.Status=DnsPass;
            Check(monitor.ReadStatus(approved,false).Protected,"recover without renewing access");
            Check(monitor.ReadStatus(approved,true).Protected && fake.HashReads==baseline+2,"explicit recheck verifies bytes");
            Check(fake.BeginReads==0, "reading or refreshing must not start or renew consent");
            monitor.EndStatus(approved);
            Check(fake.EndReads==1 && fake.BeginReads==0, "end requested for current session");
            fake.Transport="73";
            monitor.EndStatus(approved);
            Check(fake.EndReads==1 && fake.Unexpected==0, "no end command on replacement transport");
            fake.Transport="17";
            fake.Paths="package:"+Apk.Replace("Current_1","Replacement");
            fake.Hash=new String('0',64);
            Check(!monitor.ReadStatus(approved,false).Protected,"never cache across path changes");
        }

        private static void RejectRebuild(Action<Fake> change,string reason)
        {
            var fake=new Fake { Owner=Sitr, Status="Row: 0 progress=v2_ready_legacy_down_unknown" };
            var api=new Activation(fake);
            var approved=Inspect(fake,api,Plan.Managed);
            var before=api.ReadStatus(approved,false);
            Check(before.CanRebuild && !before.Protected,"legacy state is not a pass");
            change(fake);
            bool opened=false;
            try { opened=api.OpenRebuild(approved,before,()=>true); }
            catch(InvalidOperationException) { }
            Check(!opened && fake.RebuildOpens==0 && fake.Opens==0 && fake.BeginReads==0 && fake.Installs==0 &&
                fake.Assignments==0 && fake.Unexpected==0,reason);
        }
        private static void RebuildChecks()
        {
            foreach(var policy in new [] {"legacy","oldvpn","repair","partial","locked"}) {
                var fake=new Fake {Owner=Sitr,Status="Row: 0 progress=v2_ready_"+policy+"_down_unknown"};
                var api=new Activation(fake);
                var approved=Inspect(fake,api,Plan.Managed);
                var before=api.ReadStatus(approved,false);
                int baseline=fake.HashReads;
                Check(api.OpenRebuild(approved,before,()=>true) && fake.RebuildOpens==1 && fake.HashReads==baseline+1 &&
                    !before.Protected && fake.BeginReads==0 && fake.Assignments==0 && fake.Installs==0 && fake.Unexpected==0,
                    "recheck signed APK and request local review only");
                int calls=0;
                Check(!api.OpenRebuild(approved,before,()=>++calls==1) && fake.RebuildOpens==1,
                    "expired local approval between fresh read and launch");
                fake.RebuildResponse="Starting: Intent\nStatus: ok\nActivity: other/.MainActivity";
                Check(!api.OpenRebuild(approved,before,()=>true),"do not trust an unexpected foreground activity");
            }
            RejectRebuild(f=>f.Connected=false,"lost phone before rebuild");
            RejectRebuild(f=>f.Transport="34","replaced transport");
            RejectRebuild(f=>f.ReconnectAfterRead=true,"lost transport during fresh hash");
            RejectRebuild(f=>f.CurrentUser="10","different active user");
            RejectRebuild(f=>f.Owner=Andoff,"changed manager");
            RejectRebuild(f=>f.Boot="10000000-0000-4000-8000-000000000004","rebooted");
            RejectRebuild(f=>f.Hash=new string('0',64),"unverified binary, same path");
            RejectRebuild(f=>f.Status="Row: 0 progress=unavailable","expired phone session");
            RejectRebuild(f=>f.Status="Row: 0 progress=v1_ready_locked_up_pass","wrong protocol");
            RejectRebuild(f=>f.Status="Row: 0 progress=v2_ready_legacy_down_unknown\n"+DnsPass,"injected second row");
            RejectRebuild(f=>f.Status="Row: 0 progress=v2_ready_busy_down_testing","already in phone confirmation");
            RejectRebuild(f=>f.Status="Row: 0 progress=v2_none_legacy_down_unknown","no PIN");
            RejectRebuild(f=>f.Status=DnsPass,"state changed before request");
        }
        private static void UsbCase(Action<Fake> change,UsbFinish expected,int ends,int writes,
            string name,Func<bool> stillApproved=null,Fake phone=null)
        {
            var fake=phone??new Fake{Owner=Sitr};
            var api=new Activation(fake);
            var approval=Inspect(fake,api,fake.Owner==Sitr?Plan.Managed:Plan.Assign);
            fake.OnlyPhone=true;
            Check(api.Execute(approval,delegate{}).Verified,"USB approved current owner");
            var reading=api.ReadStatus(approval,false);
            int hashes=fake.HashReads;
            change(fake);
            UsbFinish result;
            try { result=api.FinishUsb(approval,reading,stillApproved??(()=>true)); }
            catch(InvalidOperationException) { result=UsbFinish.Manual; }
            Check(result==expected && fake.EndReads==ends && fake.UsbWrites==writes &&
                fake.Unexpected==0 && fake.BeginReads==1,name);
            if(ends==1) {
                Check(!approval.FollowConfirmed && fake.HashReads==hashes+1,"fresh APK check before closing USB");
                Check(api.FinishUsb(approval,reading,()=>true)==UsbFinish.Manual &&
                    fake.EndReads==ends && fake.UsbWrites==writes,"USB completion cannot be replayed");
            }
        }
        private static void UsbChecks()
        {
            const string devices="List of devices attached\r\nTESTPHONE device model:Test_Model transport_id:17\r\n";
            var target=Target.Parse(devices)[0];
            Check(Bridge.SingleTransport(target,devices) &&
                !Bridge.SingleTransport(target,devices+"192.168.1.2:5555 device transport_id:7") &&
                !Bridge.SingleTransport(target,devices+"more unauthorized transport_id:3") &&
                !Bridge.SingleTransport(target,devices.Replace("17","19")),"exactly one raw USB candidate");
            var fake=new Fake {Owner=Sitr};
            var api=new Activation(fake);
            var inspection=Inspect(fake,api,Plan.Managed);
            fake.OnlyPhone=true;
            var reading=api.ReadStatus(inspection,false);
            Check(reading.ReadyToFinish && api.FinishUsb(inspection,reading,()=>true)==UsbFinish.Manual &&
                fake.EndReads==0 && fake.UsbWrites==0,"a scan cannot authorize USB shutdown");
            Check(Activation.CloseUsb=="shell \"settings put global adb_enabled 0 && settings get global adb_enabled\"",
                "only the USB setting is changed and read back");
            UsbCase(f=>{},UsbFinish.Confirmed,1,1,"managed USB phone");
            UsbCase(f=>{},UsbFinish.Confirmed,1,1,"new assignment with current word filter",null,
                new Fake{WordStatus="Row: 0 words=current",StartAck="Result: Bundle[EMPTY_PARCEL]"});
            UsbCase(f=>f.UsbSetting="0",UsbFinish.Confirmed,1,0,"already disabled");
            UsbCase(f=>f.LoseUsb=true,UsbFinish.VerifyOnPhone,1,1,"disconnect is not success");
            foreach(var reply in new[]{"1","0\n1","",null})
                UsbCase(f=>f.UsbReadBack=reply,UsbFinish.VerifyOnPhone,1,1,"ambiguous USB read-back");
            UsbCase(f=>f.EndAck="failed",UsbFinish.VerifyOnPhone,1,0,"unverified end of session");
            UsbCase(f=>f.ReplaceAfterEnd=true,UsbFinish.VerifyOnPhone,1,0,"replacement after session closed");
            UsbCase(f=>{},UsbFinish.Manual,0,0,"missing approval receipt",null,new Fake{Owner=Sitr,StartAck="failure"});
            UsbCase(f=>f.OnlyPhone=false,UsbFinish.Manual,0,0,"multiple devices");
            UsbCase(f=>f.Wireless=true,UsbFinish.Manual,0,0,"wireless session");
            UsbCase(f=>f.UsbSetting="null",UsbFinish.Manual,0,0,"unreadable USB switch");
            UsbCase(f=>f.Boot="10000000-0000-4000-8000-000000000004",UsbFinish.Manual,0,0,"reboot");
            UsbCase(f=>f.CurrentUser="12",UsbFinish.Manual,0,0,"wrong user");
            UsbCase(f=>f.ReconnectAfterRead=true,UsbFinish.Manual,0,0,"lost device during fresh hash");
            UsbCase(f=>f.Hash=new string('0',64),UsbFinish.Waiting,0,0,"untrusted package");
            UsbCase(f=>f.Owner=Andoff,UsbFinish.Waiting,0,0,"owner changed");
            foreach(string pending in new[]{"update","missing","partial","conflict","unknown","invalid"})
                UsbCase(f=>f.WordStatus="Row: 0 words="+pending,UsbFinish.Waiting,0,0,"pending word policy");
            foreach(string pending in new[]{"v2_ready_busy_down_testing","v2_ready_locked_dns_testing",
                    "v2_ready_partial_dns_pass","v2_ready_locked_dns_fail","unavailable"})
                UsbCase(f=>f.Status="Row: 0 progress="+pending,UsbFinish.Waiting,0,0,"unfinished protection");
            int checks=0;
            UsbCase(f=>{},UsbFinish.Manual,0,0,"expired during verification",()=>++checks<2);
            checks=0;
            UsbCase(f=>{},UsbFinish.VerifyOnPhone,1,0,"expired before final command",()=>++checks<3);
        }

        private static void SetupChecks()
        {
            const string info="com.android.settings/.Settings$MyDeviceInfoActivity";
            const string dev="com.android.settings/.Settings$DevelopmentSettingsActivity";
            Action<SetupPage,string,SetupJump> open=(page,component,expected)=>{
                var f=new Fake{SetupScreen=component};
                Check(new Activation(f).OpenSetup(f.Devices()[1],page)==expected && f.Opens==1 &&
                    f.LastSetup.Contains(page==SetupPage.About?"DEVICE_INFO_SETTINGS":"APPLICATION_DEVELOPMENT_SETTINGS") &&
                    f.Assignments==0 && f.Installs==0 && f.UsbWrites==0 && f.BeginReads==0 &&
                    f.NetworkReads==0 && f.AccountReads==0 && f.HashReads==0 && f.Unexpected==0,
                    "open only the chosen settings page");
            };
            open(SetupPage.About,info,SetupJump.About);
            open(SetupPage.About,"com.android.settings/.Settings$SoftwareInfoActivity",SetupJump.Software);
            open(SetupPage.Usb,dev,SetupJump.Developer);
            open(SetupPage.Wifi,dev,SetupJump.Developer);
            open(SetupPage.Wifi,"com.android.settings/.WirelessDebuggingActivity",SetupJump.Wireless);
            foreach(var wrong in new[]{info,null,"com.other/.DevelopmentSettingsActivity",dev+"\n"+info,
                "com.android.settings/.DisabledDevelopmentSettingsActivity"})
                open(SetupPage.Usb,wrong,SetupJump.Manual);
            foreach(var bad in new[]{null,"Starting: Intent","Starting: Intent\nStatus: timeout",
                "Starting: Intent\nStatus: ok\nActivity: com.android.settings/.DisabledActivity"}) {
                var f=new Fake{SetupScreen=dev,SetupResult=bad};
                Check(new Activation(f).OpenSetup(f.Devices()[1],SetupPage.Usb)==SetupJump.Manual,"unconfirmed settings");
            }
            var old=new Fake{Api="29"};
            Check(new Activation(old).OpenSetup(old.Devices()[1],SetupPage.Wifi)==SetupJump.Manual &&
                old.Opens==0,"wireless requires Android 11");
            foreach(var item in new[]{"emulator-5554 device","TESTPHONE unauthorized","TESTPHONE offline"}) {
                var phone=Target.Parse(item+" model:Test_Model transport_id:17")[0];
                var f=new Fake();
                bool refused=false;
                try { new Activation(f).OpenSetup(phone,SetupPage.About); }
                catch(InvalidOperationException) { refused=true; }
                Check(refused && f.Opens==0 && f.Unexpected==0,"only a ready physical phone is eligible");
            }
            foreach(var change in new Action<Fake>[] { f=>f.Transport="33", f=>f.Identity="OTHER", f=>f.CurrentUser="10",
                f=>f.Connected=false, f=>f.Ambiguous=true }) {
                var f=new Fake{SetupScreen=dev};
                var phone=f.Devices()[1];
                change(f);
                bool refused=false;
                try { new Activation(f).OpenSetup(phone,SetupPage.Usb); }
                catch(InvalidOperationException) { refused=true; }
                Check(refused && f.Opens==0 && f.Unexpected==0,"no jump for a different transport, device or user");
            }
            foreach(var change in new Action<Fake>[] { f=>f.Transport="33", f=>f.CurrentUser="10",
                f=>f.Boot="00000000-0000-4000-8000-000000000099" }) {
                var f=new Fake{SetupScreen=dev,OnSetup=change};
                bool refused=false;
                try { new Activation(f).OpenSetup(f.Devices()[1],SetupPage.Wifi); }
                catch(InvalidOperationException) { refused=true; }
                Check(refused && f.Opens==1 && f.Unexpected==0,"stop when the session changes during a jump");
            }
        }

        internal static void Run()
        {
            const string target="href=\"https://github.com/mslamdeep/Sitr/releases/download/windows-v1.22.0/Sitr-Activator.exe\"";
            Check(AssistantWindow.PublishedAssistant(target)==new Version(1,22,0),"official assistant version");
            const string android=" data-android=\"0.9.3\"";
            Check(AssistantWindow.PublishedAndroid(target+android)==new Version(0,9,3),"included Android version");
            foreach(var badPair in new[] {target,android,target+android+android,target+android.Replace("0.9.3","0.9.3-beta")})
                Check(AssistantWindow.PublishedAndroid(badPair)==null,"ambiguous or missing phone version");
            foreach(var bad in new[] {target+target, "empty", target.Replace("mslamdeep","other"),
                    target.Replace("1.22.0","1.22.0-beta"), target.Replace(".exe",".exe?download=1")})
                Check(AssistantWindow.PublishedAssistant(bad)==null,"reject ambiguous update sources");
            ReleaseChecks();
            SetupChecks();
            BackgroundVersionChecks();
            StatusChecks();
            UsbChecks();
            RebuildChecks();
            ReviewNetworkAndEligibility();
            Changed("ambiguous phone after approval", f => f.Ambiguous = true);
            Changed("always-on VPN after approval", f => f.VpnApp = "org.example.client");
            Changed("VPN connected after approval", f => f.Transports = "NetworkAgentInfo\nTransports: VPN");
            Changed("DNS changed after approval", f => f.DnsMode = "off");
            Changed("disconnected before execution", f => f.Connected = false);
            Changed("same serial but a different transport", f => f.Transport = "91");
            Changed("different serial on the selected transport", f => f.Identity = "ANOTHER");
            Changed("reconnected after the second scan", f => f.ReconnectAfterRead = true);
            Changed("rebooted after consent", f => f.Boot = "00000000-0000-4000-8000-000000000002");
            Changed("an account reappeared after consent", f => f.Accounts = "Accounts: 1");
            Changed("an unreadable count is not zero", f => f.Accounts = "Permission Denial");
            Changed("secure folder added", f => f.Users += "\n  UserInfo{150:Secure Folder:10061030} running");
            Changed("work profile added", f => f.Users += "\n  UserInfo{12:Profile:1030} running");
            Changed("another owner appeared", f => f.Owner = Andoff);
            Changed("unknown APK after consent", f => f.Hash = new string('0', 64));
            BlockedPackage("unrecognized APK digest", f => f.Hash = new string('F', 64));
            BlockedPackage("additional split APK", f => f.Paths += "\npackage:" + Apk.Replace("base.apk", "split.apk"));

            var restricted = new Fake { Boot = null };
            var controller = new Activation(restricted);
            var request = Inspect(restricted, controller, Plan.Assign);
            Check(request.BootId == "boot:3", "fallback requires numeric Android boot count");
            restricted.Counter = "4";
            Reject(controller, restricted, request, "reboot when procfs restricted", 0);
            restricted.Counter = "null";
            Reject(controller, restricted, request, "missing boot count when procfs restricted", 0);

            var fake = new Fake { ApplyAssignment = false };
            var activation = new Activation(fake);
            Inspection ready = Inspect(fake, activation, Plan.Assign);
            Reject(activation, fake, ready, "successful dpm text without ownership", 1);

            Check(AssistantWindow.SinglePhone(Target.Parse("TEST device model:A transport_id:7"))!=null,"automatic selection");
            foreach(var record in new[]{"TEST unauthorized transport_id:2","TEST offline transport_id:2",
                "emulator-5576 device model:A transport_id:1","TEST device","A device transport_id:2\nB device transport_id:3"})
                Check(AssistantWindow.SinglePhone(Target.Parse(record))==null,"never guess a phone");
            var account=new Fake { Accounts="Accounts: 1" };
            var guided=new Activation(account);
            var blockedAccount=Inspect(account,guided,Plan.Blocked);
            guided.SignalGuide(blockedAccount);
            Check(guided.ShowPanel(blockedAccount, PhonePanel.Accounts) && account.Opens==1,"account review only");
            account.Counter="19";account.Boot=null;
            bool stopped=false;
            try { guided.ShowPanel(blockedAccount,PhonePanel.Accounts); } catch(InvalidOperationException) { stopped=true; }
            Check(stopped && account.Opens==1 && account.Assignments==0,"no open on stale session");
            var network=new Fake { DnsMode="off", VpnLock="1" };
            var settings=new Activation(network);
            var warning=Inspect(network,settings,Plan.Assign);
            Check(settings.ShowPanel(warning, PhonePanel.Vpn) && network.Opens==1 && network.Assignments==0,"VPN settings only");
            Complete("", Plan.Assign, 1, true);
            Complete(Andoff, Plan.Transfer, 0, false);
            Complete(Sitr, Plan.Managed, 0, true);
        }
    }
}
