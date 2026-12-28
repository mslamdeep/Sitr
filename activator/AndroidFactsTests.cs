using System;

namespace Sitr.Activation
{
    internal static class AndroidFactsTests
    {
        private const string Title = "Current Device Policy Manager state:\r\n";
        private const string Header = Title + "  Immutable state:\r\n    mHasFeature=true\r\n";
        private const string Admins = "  Enabled Device Admins (User 0, provisioningState: 0):\n    mPasswordOwner=-1\n";
        private const string Clean = Header + "  Constants:\n  Stats:\n  Encryption Status: per-user\n" +
            "  Device state cache:\n    Device Owner Type: -1\n";
        private const string Sitr = "app.sitr.local/.AdminReceiver";
        private const string Andoff = "app.plucky.dpc/.PluckyDAR";
        private const string Device = "1 owner:\r\nUser  0: admin=" + Sitr + ",DeviceOwner,Affiliated\r\n";
        private const string Profile = "User 10: admin=" + Andoff + ",ManagedProfileOwner(parentUserId=0)";
        private const string Primary = "Users:\r\n  UserInfo{0:Owner:4c13} running\r\n";

        private static void Check(bool condition, string test)
        {
            if (!condition) throw new Exception("AndroidFacts check failed: " + test);
        }

        private static string OwnerBlock(string admin, string package)
        {
            return "  Device Owner: \n    admin=ComponentInfo{" + admin + "}\n    package=" + package +
                "\n    isOrganizationOwnedDevice=true\n    User ID: 0\n";
        }

        internal static void Run()
        {
            string sitr = Header + OwnerBlock("app.sitr.local/app.sitr.local.AdminReceiver", "app.sitr.local");
            string andoff = Header + OwnerBlock(Andoff, "app.plucky.dpc");
            string details = "  Admin Services:\n    User: 0\n      Package: app.plucky.dpc\n" +
                "  Enabled Device Admins (User -1, provisioningState: 0):\n" + Admins +
                "  Device state cache:\n    Device Owner Type: 0\n";
            string profile = "  Profile Owner (User 10):\n    admin=ComponentInfo{" + Andoff + "}\n";
            Check(AndroidFacts.Owner(Device, sitr + details) == OwnerKind.Sitr, "android 16");
            const string samsung = "١ owner:\nUser  ٠: admin=app.sitr.local/.AdminReceiver,DeviceOwner,Affiliated";
            Check(AndroidFacts.Owner(samsung, sitr + details) == OwnerKind.Sitr, "Arabic Samsung with ASCII dump");
            Check(AndroidFacts.Owner(samsung.Replace('١', '۱').Replace('٠', '۰'), sitr + details) == OwnerKind.Sitr,
                "Persian owner count and user");
            string two = samsung.Replace("١ owner:", "٢ owners:") + "\n" +
                Profile.Replace("10", "۱۰").Replace("=0)", "=٠)");
            Check(AndroidFacts.Owner(two, sitr + profile + details) == OwnerKind.Sitr, "localized profile and parent");
            Check(AndroidFacts.Owner(samsung, andoff) == OwnerKind.Unknown, "localized owner contradicts dump");
            Check(AndroidFacts.Owner(samsung.Replace(" ٠:", " ١:"), sitr) == OwnerKind.Unknown, "localized user mismatch");
            Check(AndroidFacts.Owner(two.Replace("۱۰:", "0:"), sitr + profile) == OwnerKind.Unknown, "duplicate user across scripts");
            Check(AndroidFacts.Owner(samsung.Replace("١ owner:", "٢ owners:"), sitr) == OwnerKind.Unknown, "localized missing row");
            Check(AndroidFacts.Owner(samsung.Replace("٠:", "٢١٤٧٤٨٣٦٤٨:"), null) == OwnerKind.Unknown, "localized user overflow");
            Check(AndroidFacts.Owner(two.Replace("=٠)", "=۲۱۴۷۴۸۳۶۴۸)"), sitr + profile) == OwnerKind.Unknown, "parent overflow");
            Check(AndroidFacts.Owner(samsung.Replace("local/", "local١/"), null) == OwnerKind.Unknown, "keep package syntax");
            Check(AndroidFacts.Owner(samsung.Replace("٠:", "\uFF10:"), sitr) == OwnerKind.Unknown, "unsupported digit");
            Check(AndroidFacts.Owner(Device, null) == OwnerKind.Sitr, "short name");
            Check(AndroidFacts.Owner(null, sitr) == OwnerKind.Sitr, "expanded name");
            Check(AndroidFacts.Owner(Device.Replace(Sitr, "app.plucky.dpc/app.plucky.dpc.PluckyDAR"),
                andoff) == OwnerKind.Andoff, "andoff");
            Check(AndroidFacts.Owner("no owners\r\n", Clean) == OwnerKind.None, "android 14 early");
            Check(AndroidFacts.Owner("no owners", Header + Admins) == OwnerKind.None, "android 14");
            Check(AndroidFacts.Owner("usage: dpm set-active-admin ...\r\n\r\nError: unknown command 'list-owners'",
                Title + Admins) == OwnerKind.None, "legacy fallback");
            Check(AndroidFacts.Owner("Unknown command: list-owners", andoff) == OwnerKind.Andoff, "legacy owner");
            Check(AndroidFacts.Owner("Unsupported command list-owners", Clean) == OwnerKind.None, "legacy clean");
            Check(AndroidFacts.Owner("Unknown option: invalid", Clean) == OwnerKind.Unknown, "unrelated failure");
            Check(AndroidFacts.Owner(null, Title + Admins + "  " + Sitr + ":\n") == OwnerKind.None, "ordinary admin");
            Check(AndroidFacts.Owner("1 owner:\n" + Profile, Header + profile) == OwnerKind.Other, "managed profile");
            Check(AndroidFacts.Owner(Device.Replace("DeviceOwner", "ProfileOwner"), "") == OwnerKind.Other, "profile only");
            Check(AndroidFacts.Owner(Device.Replace("1 owner:", "2 owners:") + Profile,
                sitr + profile + details) == OwnerKind.Sitr, "owner and profile");
            Check(AndroidFacts.Owner(Device.Replace("User  0", "User 12"), null) == OwnerKind.Other, "another user");
            Check(AndroidFacts.Owner(Device.Replace(Sitr, "app.sitr.local/.Other"), null) == OwnerKind.Other, "wrong receiver");
            Check(AndroidFacts.Owner(Device.Replace(Sitr, "app.sitr.local.copy/.AdminReceiver"), null) == OwnerKind.Other, "wrong package");
            Check(AndroidFacts.Owner(Device.Replace(Sitr, "app.plucky.dpc/.PluckyDAR2"), null) == OwnerKind.Other, "wrong source");
            Check(AndroidFacts.Owner(Device, andoff) == OwnerKind.Unknown, "contradiction");
            Check(AndroidFacts.Owner("no owners", sitr) == OwnerKind.Unknown, "conflicting absence");
            Check(AndroidFacts.Owner(null, null) == OwnerKind.Unknown, "no evidence");
            Check(AndroidFacts.Owner("no owners", Header) == OwnerKind.Unknown, "truncated policy");
            Check(AndroidFacts.Owner("", Header + "Device Owner:\n  admin=ComponentInfo{" + Sitr + "}\n" + Admins)
                == OwnerKind.Unknown, "missing owner user");
            Check(AndroidFacts.Owner("", Clean.Replace("Type: -1", "Type: 0")) == OwnerKind.Unknown, "cache only");
            Check(AndroidFacts.Owner(Device, sitr + details.Replace("Type: 0", "Type: -1")) == OwnerKind.Unknown, "stale cache");
            Check(AndroidFacts.Owner("no owners", Clean + "mDeviceOwner=unknown") == OwnerKind.Unknown, "vendor field");
            Check(AndroidFacts.Owner("no owners", Clean + "*** SERVICE device_policy DUMP TIMEOUT ***") == OwnerKind.Unknown, "timeout");
            Check(AndroidFacts.Owner(Device, sitr.Replace("package=app.sitr.local", "package=other"))
                == OwnerKind.Unknown, "mismatched package");
            Check(AndroidFacts.Owner("no owners", Clean + "Permission Denial: device_policy") == OwnerKind.Unknown, "denial");
            Check(AndroidFacts.Owner("adb: device offline", Clean) == OwnerKind.Unknown, "lost connection");
            Check(AndroidFacts.Owner(Device.Replace("1 owner:", "2 owners:"), null) == OwnerKind.Unknown, "truncated list");
            Check(AndroidFacts.Owner("no owners\nerror: closed", null) == OwnerKind.Unknown, "list error");
            Check(AndroidFacts.Owner("no owners", Clean + "Device Owner: unparsed") == OwnerKind.Unknown, "unknown format");

            Check(AndroidFacts.AccountCount("  Accounts: 0\r\n") == 0, "no accounts");
            Check(AndroidFacts.AccountCount("Accounts: 2\n Accounts: 1") == 3, "count projection");
            Check(AndroidFacts.AccountCount("User UserInfo{0:Owner:4c13}:\n Accounts: 0\n AccountId, Action_Type\n" +
                " Accounts History\nUser UserInfo{10:Profile:1030}:\n Accounts: 1\n") == 1, "full account dump");
            Check(AndroidFacts.AccountCount("User UserInfo{0:Owner:4c13}:\n Accounts: 0\nUser UserInfo{10:Profile:1030}:\n")
                == -1, "truncated account dump");
            Check(AndroidFacts.AccountCount("Accounts: 0\nPermission Denial") == -1, "account denial");
            Check(AndroidFacts.AccountCount("Accounts: 2147483647\nAccounts: 1") == -1, "total overflow");
            Check(AndroidFacts.AccountCount("Accounts: -1") == -1, "negative");
            Check(AndroidFacts.AccountCount("Accounts: 0 trailing") == -1, "bad number");
            Check(AndroidFacts.AccountCount(null) == -1 && AndroidFacts.AccountCount("Accounts History") == -1, "no count");

            string work = Primary + "  UserInfo{12:Profile:1030} running\n";
            string folder = Primary + "  UserInfo{150:Secure Folder:10061030} running\n";
            string namesOnly = Primary + "  UserInfo{10:Work profile:410}\n  UserInfo{11:Secure Folder:410}";
            Check(AndroidFacts.UserCount(Primary) == 1, "primary");
            Check(AndroidFacts.UserCount(work) == 2 && AndroidFacts.HasWorkProfile(work), "managed profile flag");
            Check(AndroidFacts.HasSecureFolder(folder) && !AndroidFacts.HasWorkProfile(folder), "samsung profile");
            Check(AndroidFacts.HasSecureFolder(folder.Replace("10061030", "61090")), "alternate secure flags");
            Check(!AndroidFacts.HasSecureFolder(namesOnly) && !AndroidFacts.HasWorkProfile(namesOnly), "labels alone");
            Check(AndroidFacts.UserCount("Users:\n  UserInfo{12:Owner:4c13} running") == -1, "no user zero");
            Check(AndroidFacts.UserCount(Primary + " UserInfo{0:Duplicate:4c13}") == -1, "duplicate id");
            Check(AndroidFacts.UserCount(Primary + " UserInfo{12:Bad:xyz}") == -1, "bad flags");
            Check(AndroidFacts.UserCount(folder + "error: closed") == -1 &&
                !AndroidFacts.HasSecureFolder(folder + "error: closed"), "partial users");
            Check(AndroidFacts.UserCount("") == -1 && AndroidFacts.UserCount("Users:") == -1, "unknown users");
        }
    }
}
