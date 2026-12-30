using System;
using System.Collections.Generic;
using System.Globalization;
using System.IO;
using System.Text.RegularExpressions;

namespace Sitr.Activation
{
    internal enum OwnerKind { Unknown, None, Sitr, Andoff, Other }

    // Parse only the command's structural fields. This cannot authenticate an APK signer.
    internal static class AndroidFacts
    {
        private const string Component = @"([A-Za-z_][A-Za-z0-9_.]*)/(\.?[A-Za-z_$][A-Za-z0-9_.$]*)";
        private const string ListDigit = @"[0-9\u0660-\u0669\u06F0-\u06F9]";
        private static readonly Regex OwnerHeader = new Regex(
            @"^([1-9\u0661-\u0669\u06F1-\u06F9]" + ListDigit + @"*) owners?:$");
        private static readonly Regex OwnerLine = new Regex(
            @"^User\s+(" + ListDigit + @"+):\s*admin=" + Component +
            @",\s*(DeviceOwner|ProfileOwner|ManagedProfileOwner\(parentUserId=(" + ListDigit + @"+)\))(?:,\s*Affiliated)?$");
        private static readonly Regex AdminLine = new Regex(@"^admin=ComponentInfo\{" + Component + @"\}$");
        private static readonly Regex Profile = new Regex(@"^Profile Owner \(User ([0-9]+)\):$");
        private static readonly Regex UserLine = new Regex(
            @"^UserInfo\{([0-9]+):([^{}\r\n]*):([a-fA-F0-9]{1,8})\}(?:\s+running)?$");
        private static readonly Regex Failure = new Regex(
            @"(?:^|[\r\n])[ \t]*(?:error\b|exception\b|failure\b|unknown command|permission deni|access denied|" +
            @"securityexception|(?:java|android)\.\S*Exception\b|can't find service|service not found|adb[:.]|" +
            @"dump timeout|dump of service .*timed out|timeout\b|device offline|/system/bin/sh:|\*\*\* SERVICE .*DUMP TIMEOUT)",
            RegexOptions.IgnoreCase | RegexOptions.CultureInvariant);

        private static bool Number(string text, out int number)
        {
            return Int32.TryParse(text, NumberStyles.None, CultureInfo.InvariantCulture, out number);
        }

        // dpm list-owners can localize numbers even when dumpsys uses ASCII.
        // Convert only the captured numeric fields, never a component name.
        private static bool ListNumber(string text, out int number)
        {
            char[] digits = text.ToCharArray();
            for (int i = 0; i < digits.Length; i++)
            {
                char c = digits[i];
                if (c >= '\u0660' && c <= '\u0669') digits[i] = (char)('0' + c - '\u0660');
                else if (c >= '\u06F0' && c <= '\u06F9') digits[i] = (char)('0' + c - '\u06F0');
            }
            return Number(new string(digits), out number);
        }

        // Keep the full identity for agreement checks, even for two unrelated third-party owners.
        private sealed class Snapshot
        {
            internal int User = -1;
            internal string Admin;
            internal bool Profiles;
            internal OwnerKind Kind
            {
                get
                {
                    if (Admin == null) return Profiles ? OwnerKind.Other : OwnerKind.None;
                    if (User != 0) return OwnerKind.Other;
                    if (Admin == "app.sitr.local/app.sitr.local.AdminReceiver") return OwnerKind.Sitr;
                    if (Admin == "app.plucky.dpc/app.plucky.dpc.PluckyDAR") return OwnerKind.Andoff;
                    return OwnerKind.Other;
                }
            }
        }

        private static string Expanded(string package, string receiver)
        {
            return package + "/" + (receiver.StartsWith(".", StringComparison.Ordinal) ? package : "") + receiver;
        }

        private static Snapshot FromList(string listed)
        {
            Snapshot result = new Snapshot();
            string[] rows = listed.Trim().Split(new[] { '\r', '\n' }, StringSplitOptions.RemoveEmptyEntries);
            if (rows.Length == 1 && rows[0] == "no owners") return result;
            if (rows.Length < 2) return null;
            Match header = OwnerHeader.Match(rows[0].Trim());
            int expected;
            if (!header.Success || !ListNumber(header.Groups[1].Value, out expected) || expected != rows.Length - 1)
                return null;
            HashSet<int> users = new HashSet<int>();
            for (int i = 1; i < rows.Length; i++)
            {
                Match row = OwnerLine.Match(rows[i].Trim());
                int id, parent;
                if (!row.Success || !ListNumber(row.Groups[1].Value, out id) || !users.Add(id)) return null;
                if (row.Groups[5].Success && !ListNumber(row.Groups[5].Value, out parent)) return null;
                if (row.Groups[4].Value != "DeviceOwner") { result.Profiles = true; continue; }
                if (result.Admin != null) return null;
                result.User = id;
                result.Admin = Expanded(row.Groups[2].Value, row.Groups[3].Value);
            }
            return result;
        }

        private static Snapshot FromDump(string dump)
        {
            if (Failure.IsMatch(dump)) return null;
            Snapshot result = new Snapshot();
            bool header = false, device = false, adminSection = false, feature = false, passwordOwner = false;
            bool constants = false, encryption = false;
            bool? cachedOwner = null;
            string package = null;
            using (StringReader input = new StringReader(dump))
            {
                string raw;
                while ((raw = input.ReadLine()) != null)
                {
                    string line = raw.Trim();
                    if (line.Length == 0) continue;
                    if (line == "Current Device Policy Manager state:")
                    {
                        if (header) return null;
                        header = true;
                        continue;
                    }
                    if (!header || line == "mHasFeature=false") return null;
                    if (line == "mHasFeature=true") feature = true;
                    if (line == "Constants:") constants = true;
                    if (constants && line.StartsWith("Encryption Status: ", StringComparison.Ordinal)) encryption = true;
                    if (line.StartsWith("Device Owner Type:", StringComparison.Ordinal))
                    {
                        if (cachedOwner.HasValue || !Regex.IsMatch(line, @"^Device Owner Type: (?:-1|[0-9]+)$")) return null;
                        cachedOwner = line != "Device Owner Type: -1";
                        continue;
                    }
                    if (Regex.IsMatch(line, @"^Enabled Device Admins \(User 0(?:, provisioningState: [0-9]+)?\):$"))
                        adminSection = true;
                    if (adminSection && Regex.IsMatch(line, @"^mPasswordOwner=-?[0-9]+$")) passwordOwner = true;
                    if (line == "Device Owner:")
                    {
                        if (device || result.Admin != null || adminSection) return null;
                        device = true;
                    }
                    else if (Profile.IsMatch(line))
                    {
                        if (device || adminSection) return null;
                        result.Profiles = true;
                    }
                    else if (Regex.IsMatch(line, @"^m?(?:Device|Profile)\s*Owner\b", RegexOptions.IgnoreCase))
                    {
                        // Unknown OEM notation or an incomplete owner record never means "unmanaged".
                        return null;
                    }
                    else if (device)
                    {
                        if (line.StartsWith("admin=", StringComparison.Ordinal))
                        {
                            Match admin = AdminLine.Match(line);
                            if (!admin.Success || result.Admin != null) return null;
                            package = admin.Groups[1].Value;
                            result.Admin = Expanded(package, admin.Groups[2].Value);
                        }
                        else if (line.StartsWith("package=", StringComparison.Ordinal))
                        {
                            if (line != "package=" + package) return null;
                        }
                        else if (line.StartsWith("User ID:", StringComparison.Ordinal))
                        {
                            if (result.Admin == null || !Number(line.Substring(8).Trim(), out result.User)) return null;
                            device = false;
                        }
                        else if (line.EndsWith(":", StringComparison.Ordinal)) return null;
                    }
                }
            }
            // Android 10 can lack both list-owners and the modern immutable-state section.
            // Require evidence past the owners block before inferring absence from a negative dump.
            if (!header || device || (cachedOwner.HasValue && cachedOwner.Value != (result.Admin != null))) return null;
            if (result.Admin == null && !result.Profiles &&
                !(adminSection && passwordOwner) && !(feature && constants && encryption)) return null;
            return result;
        }

        private static bool Unsupported(string listed)
        {
            if (String.IsNullOrWhiteSpace(listed)) return true;
            // Legacy dpm may print its usage before the error for an unsupported subcommand.
            string message = listed.Trim();
            int last = Math.Max(message.LastIndexOf('\n'), message.LastIndexOf('\r'));
            if (last >= 0)
            {
                if (!message.StartsWith("usage: dpm ", StringComparison.OrdinalIgnoreCase) ||
                    Failure.IsMatch(message.Substring(0, last))) return false;
                message = message.Substring(last + 1).Trim();
            }
            return Regex.IsMatch(message,
                @"^(?:Error:\s*)?(?:Unknown (?:command|option)|Unsupported command|Unrecognized command):?\s+['""]?list-owners['""]?\.?$",
                RegexOptions.IgnoreCase | RegexOptions.CultureInvariant);
        }

        internal static OwnerKind Owner(string listed, string policyDump)
        {
            bool unsupported = Unsupported(listed);
            Snapshot list = unsupported ? null : FromList(listed);
            if (!unsupported && list == null) return OwnerKind.Unknown;
            if (String.IsNullOrWhiteSpace(policyDump)) return list == null ? OwnerKind.Unknown : list.Kind;
            Snapshot dump = FromDump(policyDump);
            if (dump == null) return OwnerKind.Unknown;
            if (list != null && (list.Kind != dump.Kind || list.Admin != dump.Admin || list.User != dump.User))
                return OwnerKind.Unknown;
            return dump.Kind;
        }

        // The caller normally supplies just the "Accounts: N" projection. For unfiltered dumps,
        // inspect section headers only; never retain, format, or return account details.
        internal static int AccountCount(string dump)
        {
            if (String.IsNullOrWhiteSpace(dump) || Failure.IsMatch(dump)) return -1;
            int total = 0, rows = 0;
            HashSet<int> ids = new HashSet<int>();
            bool awaiting = false;
            using (StringReader input = new StringReader(dump))
            {
                string raw;
                while ((raw = input.ReadLine()) != null)
                {
                    string line = raw.Trim();
                    if (line.Length == 0) continue;
                    if (line.StartsWith("User ", StringComparison.Ordinal))
                    {
                        Match user = Regex.Match(line, @"^User UserInfo\{([0-9]+):[^{}]*:[0-9a-fA-F]+\}:$");
                        int id;
                        if (awaiting || rows != ids.Count || !user.Success ||
                            !Number(user.Groups[1].Value, out id) || !ids.Add(id)) return -1;
                        awaiting = true;
                    }
                    else if (line.StartsWith("Accounts:", StringComparison.Ordinal))
                    {
                        int count;
                        if ((ids.Count > 0 && !awaiting) || !Number(line.Substring(9).Trim(), out count)
                            || count > Int32.MaxValue - total) return -1;
                        total += count;
                        rows++;
                        awaiting = false;
                    }
                    else if (awaiting || ids.Count == 0) return -1;
                }
            }
            return rows > 0 && !awaiting && (ids.Count == 0 || ids.Contains(0)) ? total : -1;
        }

        private static int Users(string list, out bool secure, out bool work)
        {
            secure = work = false;
            if (String.IsNullOrWhiteSpace(list)) return -1;
            string[] rows = list.Trim().Split(new[] { '\r', '\n' }, StringSplitOptions.RemoveEmptyEntries);
            if (rows.Length < 2 || rows[0].Trim() != "Users:") return -1;
            HashSet<int> ids = new HashSet<int>();
            for (int i = 1; i < rows.Length; i++)
            {
                Match row = UserLine.Match(rows[i].Trim());
                int id;
                uint flags;
                if (!row.Success || !Number(row.Groups[1].Value, out id) || !ids.Add(id) ||
                    !UInt32.TryParse(row.Groups[3].Value, NumberStyles.HexNumber,
                                     CultureInfo.InvariantCulture, out flags)) return -1;
                if (id == 0) continue;
                // Samsung's Secure Folder may itself carry FLAG_MANAGED_PROFILE. These
                // labels are hints only: any additional user blocks single-user setup.
                bool managed = (flags & 0x20) != 0;
                bool folder = id >= 150 && id < 160 && ((flags & 0x20000) != 0 ||
                    (managed && (String.Equals(row.Groups[2].Value, "Secure Folder", StringComparison.OrdinalIgnoreCase)
                                 || row.Groups[2].Value == "\u0627\u0644\u0645\u062c\u0644\u062f \u0627\u0644\u0622\u0645\u0646")));
                secure |= folder;
                work |= managed && !folder;
            }
            return ids.Contains(0) ? ids.Count : -1;
        }

        internal static int UserCount(string list)
        {
            bool secure, work;
            return Users(list, out secure, out work);
        }

        internal static bool HasSecureFolder(string list)
        {
            bool secure, work;
            return Users(list, out secure, out work) > 0 && secure;
        }

        internal static bool HasWorkProfile(string list)
        {
            bool secure, work;
            return Users(list, out secure, out work) > 0 && work;
        }
    }
}
