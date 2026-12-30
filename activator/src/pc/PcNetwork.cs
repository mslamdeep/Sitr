using System;
using System.Diagnostics;
using System.Globalization;
using System.IO;
using System.Text.RegularExpressions;
using System.Threading;
using System.Threading.Tasks;

namespace Sitr.Activation
{
    internal sealed class PcDns
    {
        internal bool HasRoot, Family, Owned, Conflict, Triple, TriplePending;
        internal int Exceptions;
    }

    // Effective NRPT and local rules are separate. A policy applied by somebody else
    // is never evidence that this application has an entry it may remove.
    internal static class PcNetwork
    {
        private enum Operation { Read, Install, Restore, EnableTriple, DisableTriple }

        internal static PcDns Read() { return Run(Operation.Read); }

        internal static void Install()
        {
            PcDns state = Run(Operation.Install);
            if (!state.Owned || !state.Family || state.Conflict)
                throw new InvalidOperationException(I18n.T("لم يتأكد تطبيق فلتر سِتر في ويندوز. راجع حالة الحماية."));
        }

        internal static void Restore()
        {
            PcDns state = Run(Operation.Restore);
            if (state.Owned) throw new InvalidOperationException(I18n.T("تعذّرت إزالة قاعدة سِتر. راجع حالة الحماية."));
        }

        internal static void EnableTriple()
        {
            if (!Run(Operation.EnableTriple).Triple)
                throw new InvalidOperationException(I18n.T("لم يتأكّد تشغيل الفلتر الثلاثي في ويندوز."));
        }

        internal static void DisableTriple()
        {
            if (Run(Operation.DisableTriple).TriplePending)
                throw new InvalidOperationException(I18n.T("لم تكتمل استعادة إعدادات الفلتر الثلاثي. أبقِ خدمة سِتر قيد التشغيل."));
        }

        // The child only returns fixed states and an exception count, never DNS names,
        // administrator comments, rule identifiers or text for use in another command.
        internal static PcDns Parse(string line)
        {
            Match m = Regex.Match(line ?? "",
                @"\ASITR2\|(none|family|loop|other|multiple)\|(none|family|loop|other|multiple)\|(none|owned|altered)\|(off|pending|active)\|(0|[1-9][0-9]{0,9})(?:\r?\n)?\z",
                RegexOptions.CultureInvariant);
            int count;
            if (!m.Success || !Int32.TryParse(m.Groups[5].Value, NumberStyles.None, CultureInfo.InvariantCulture, out count))
                throw new InvalidDataException(I18n.T("تعذّرت قراءة سياسة أسماء النطاقات في ويندوز."));
            string effective = m.Groups[1].Value, local = m.Groups[2].Value, marker = m.Groups[3].Value;
            bool owned = marker == "owned", active = m.Groups[4].Value == "active", pending = m.Groups[4].Value != "off";
            if ((owned && local != "family" && local != "multiple" && !(pending && local == "loop")) ||
                (active && (effective != "loop" || local != "loop" || marker == "altered")))
                throw new InvalidDataException(I18n.T("لم يتأكد تطابق قاعدة سِتر المحلية."));
            return new PcDns {
                HasRoot = effective != "none",
                Family = effective == "family",
                Owned = owned,
                Triple = active,
                TriplePending = pending,
                Conflict = !active && (pending || effective == "loop" || local == "loop" ||
                    effective == "other" || effective == "multiple" || local == "other" ||
                    local == "multiple" || marker == "altered" || (local != "none" && effective == "none")),
                Exceptions = count
            };
        }

        // All command fragments are constants. Resolve the GUID inside the same process
        // immediately before removal and require every identifying property to agree.
        private const string Inspect = @"
$ErrorActionPreference='Stop'
$PSModuleAutoLoadingPreference='None'
$ProgressPreference='SilentlyContinue'
Import-Module -Name ($PSHOME+'\Modules\DnsClient\DnsClient.psd1') -ErrorAction Stop
$marker='Sitr.Windows.Family/871c3422-1ba2-401c-aa84-f612dc484da6'
$title='Sitr Family DNS'
$servers=@('185.228.168.168','185.228.169.168','2a0d:2a00:1::','2a0d:2a00:2::')
$loop=@('127.0.0.1','::1')
$prefix='Sitr.Windows.Triple/'
$tripleTitle='Sitr Triple DNS'
$journalPath='SOFTWARE\Sitr\NetworkV1'
$journalName='NrptTriple'
$guidPattern='[A-Fa-f0-9]{8}-(?:[A-Fa-f0-9]{4}-){3}[A-Fa-f0-9]{12}'
function Test-Family($list) {
    $seen=@{}
    foreach ($ip in $list) {
        $s=[string]$ip
        if ($servers -cnotcontains $s -or $seen.ContainsKey($s)) { return $false }
        $seen[$s]=$true
    }
    return ($seen[$servers[0]] -and $seen[$servers[1]])
}
function Get-RootKind($rules) {
    if ($rules.Count -eq 0) { return 'none' }
    if ($rules.Count -ne 1) { return 'multiple' }
    $rule=$rules[0]
    if (@($rule.Namespace).Count -ne 1 -or $rule.DirectAccessEnabled) { return 'other' }
    if (Test-Family $rule.NameServers) { return 'family' }
    if ($rule.NameServers.Count -eq 2 -and $rule.NameServers -contains $loop[0] -and
        $rule.NameServers -contains $loop[1]) { return 'loop' }
    return 'other'
}
function Test-PlainRoot($r) {
    if ($r.Name -cnotmatch ('^\{'+$guidPattern+'\}\z') -or
        @($r.Namespace).Count -ne 1 -or $r.Namespace -cnotcontains '.' -or
        $r.Version -ne 2 -or $r.NameEncoding -cne 'Disable' -or
        $r.DirectAccessEnabled -ne $false -or $r.DnsSecEnabled -ne $false -or
        $r.DirectAccessDnsServers -or $r.DirectAccessProxyName -or $r.DirectAccessProxyType -or
        $r.DirectAccessQueryIPsecEncryption -or $r.DirectAccessQueryIPsecRequired -or
        $r.DnsSecQueryIPsecEncryption -or $r.DnsSecQueryIPsecRequired -or
        $r.DnsSecValidationRequired -or $r.IPsecCARestriction) { return $false }
    return $true
}
function Get-LabelHash($r) {
    $label=[string]$r.DisplayName
    $text=$label.Length.ToString([Globalization.CultureInfo]::InvariantCulture)+':'+$label+([string]$r.Comment)
    $hash=[Security.Cryptography.SHA256]::Create()
    try { return [Convert]::ToBase64String($hash.ComputeHash([Text.Encoding]::Unicode.GetBytes($text))) }
    finally { $hash.Dispose() }
}
function Read-Journal {
    $key=[Microsoft.Win32.Registry]::LocalMachine.OpenSubKey($journalPath)
    if ($null -eq $key) { return '' }
    try {
        if ($key.GetValueNames() -notcontains $journalName) { return '' }
        if ($key.GetValueKind($journalName) -ne 'String') { return 'invalid' }
        $value=$key.GetValue($journalName)
        if (!$value) { return 'invalid' }
        return $value
    } finally { $key.Dispose() }
}
function Get-Recovery($saved,$local,$tags) {
    if (!$saved) { return $null }
    $parts=$saved.Split('|')
    if ($parts[0] -ceq 'add' -and $parts.Count -eq 2 -and $parts[1] -cmatch ('^'+$guidPattern+'\z')) {
        if ($tags.Count -eq 0) { return @{Mode='add'; Applied=$false} }
        $r=$tags[0]
        if ($tags.Count -ne 1 -or !(Test-PlainRoot $r) -or
            ![string]::Equals($r.Comment,($prefix+$parts[1]),[StringComparison]::Ordinal) -or
            ![string]::Equals($r.DisplayName,$tripleTitle,[StringComparison]::Ordinal) -or
            ($r.NameServers -join ',') -cne ($loop -join ',')) { return $null }
        return @{Mode='add'; Applied=$true; Id=$r.Name}
    }
    if ($parts[0] -cne 'replace' -or $parts.Count -ne 4 -or $tags.Count -ne 0 -or
        $parts[1] -cnotmatch ('^\{'+$guidPattern+'\}\z')) { return $null }
    $original=$parts[2].Split(',')
    if (!(Test-Family $original)) { return $null }
    $matchesById=@($local | Where-Object { $_.Name -eq $parts[1] })
    $r=$matchesById[0]
    if ($matchesById.Count -ne 1 -or !(Test-PlainRoot $r) -or
        ![string]::Equals((Get-LabelHash $r),$parts[3],[StringComparison]::Ordinal)) { return $null }
    $values=$r.NameServers -join ','
    $applied=$values -ceq ($loop -join ',')
    if (!$applied -and $values -cne $parts[2]) { return $null }
    return @{Mode='replace'; Applied=$applied; Id=$r.Name; Original=$original}
}
function Read-SitrPolicy {
    $effective=@(DnsClient\Get-DnsClientNrptPolicy -Effective)
    $local=@(DnsClient\Get-DnsClientNrptRule)
    foreach ($r in ($effective+$local)) {
        if (!$r.Namespace -or [string]::IsNullOrWhiteSpace([string]$r.Namespace)) { throw 'namespace' }
    }
    $roots=@($effective | Where-Object { $_.Namespace -ccontains '.' })
    $localRoots=@($local | Where-Object { $_.Namespace -ccontains '.' })
    $kind=Get-RootKind $roots
    $localKind=Get-RootKind $localRoots
    $usesLoop=$false
    foreach ($r in ($roots+$localRoots)) {
        foreach ($ip in $r.NameServers) {
            if ([Net.IPAddress]::IsLoopback([Net.IPAddress]$ip)) { $usesLoop=$true }
        }
    }
    $tripleTags=@($local | Where-Object { $_.Comment -like ($prefix+'*') -or $_.DisplayName -eq $tripleTitle })
    $saved=Read-Journal
    $recovery=Get-Recovery $saved $local $tripleTags
    $triple='off'
    if ($saved -or $tripleTags.Count) { $triple='pending' }
    $tags=@($local | Where-Object { $_.Comment -like 'Sitr.Windows.Family/*' -or $_.DisplayName -eq $title })
    $tag='none'
    $id=$null
    if ($tags.Count -gt 0) {
        $tag='altered'
        $entry=$tags[0]
        $normal=($entry.NameServers -join ',') -ceq ($servers -join ',')
        $converted=$recovery.Mode -eq 'replace' -and $recovery.Id -eq $entry.Name -and
            ($recovery.Original -join ',') -ceq ($servers -join ',')
        if ($tags.Count -eq 1 -and (Test-PlainRoot $entry) -and ($normal -or $converted) -and
            [string]::Equals($entry.Comment,$marker,[StringComparison]::Ordinal) -and
            [string]::Equals($entry.DisplayName,$title,[StringComparison]::Ordinal)) {
            $tag='owned'
            $id=$tags[0].Name
        }
    }
    if ($kind -eq 'loop' -and $localKind -eq 'loop' -and $recovery.Applied -and $tag -ne 'altered') {
        $triple='active'
    }
    return @{Effective=$kind; Local=$localKind; Tag=$tag; Triple=$triple; Saved=$saved;
             Recovery=$recovery; UsesLoop=$usesLoop; LocalRoot=$localRoots[0]; Root=$roots[0];
             Id=$id; Exceptions=($effective.Count-$roots.Count)}
}
$state=Read-SitrPolicy
";
        private const string CheckDomain = @"
$computer=@(([wmisearcher]'SELECT PartOfDomain FROM Win32_ComputerSystem').Get())
if ($computer.Count -ne 1 -or $computer[0].PartOfDomain -ne $false) { throw 'domain' }
$state=Read-SitrPolicy
if ($state.Triple -ne 'off') { throw 'pending' }
";
        private const string Add = CheckDomain + @"
if ($state.Effective -ne 'none' -or $state.Local -ne 'none' -or $state.Tag -ne 'none') { throw 'existing' }
$null=DnsClient\Add-DnsClientNrptRule -Namespace '.' -NameServers $servers -NameEncoding Disable -DisplayName $title -Comment $marker -Confirm:$false
$null=DnsClient\Clear-DnsClientCache
for ($i=0; $i -lt 10; $i++) {
    $state=Read-SitrPolicy
    if ($state.Effective -eq 'family' -and $state.Local -eq 'family' -and $state.Tag -eq 'owned') { break }
    [Threading.Thread]::Sleep(200)
}
";
        private const string Remove = @"
if ($state.Tag -ne 'owned' -or $state.Triple -ne 'off') { throw 'not owned' }
$id=$state.Id
$state=Read-SitrPolicy
if ($state.Tag -ne 'owned' -or $state.Id -cne $id -or $state.Triple -ne 'off') { throw 'changed' }
$null=DnsClient\Remove-DnsClientNrptRule -Name $id -Force -Confirm:$false
$null=DnsClient\Clear-DnsClientCache
$state=Read-SitrPolicy
if ($state.Tag -ne 'none') { throw 'not removed' }
";
        // A single durable value precedes the change. Existing entries keep all their
        // metadata. Created entries carry a random marker chosen before the add call.
        private const string Recovery = @"
function Save-SitrPlan($value) {
    $key=[Microsoft.Win32.Registry]::LocalMachine.CreateSubKey($journalPath)
    try {
        if ($key.GetValueNames() -contains $journalName) { throw 'pending' }
        $key.SetValue($journalName,$value,[Microsoft.Win32.RegistryValueKind]::String)
        $key.Flush()
    } finally { $key.Dispose() }
}
function Undo-SitrTriple($expected) {
    $current=Read-SitrPolicy
    if (!$expected -or $expected -cne $current.Saved -or !$current.Recovery) { throw 'changed' }
    $undo=$current.Recovery
    if ($undo.Applied) {
        if ($undo.Mode -eq 'add') {
            $null=DnsClient\Remove-DnsClientNrptRule -Name $undo.Id -Force -Confirm:$false
        } else {
            $null=DnsClient\Set-DnsClientNrptRule -Name $undo.Id -NameServers $undo.Original -Confirm:$false
        }
        $null=DnsClient\Clear-DnsClientCache
    }
    for ($i=0; $i -lt 12; $i++) {
        $current=Read-SitrPolicy
        if ($current.Saved -cne $expected) { throw 'changed' }
        if ($current.Recovery -and !$current.Recovery.Applied -and !$current.UsesLoop) { break }
        [Threading.Thread]::Sleep(200)
    }
    if (!$current.Recovery -or $current.Recovery.Applied -or $current.UsesLoop) { throw 'still local' }
    $key=[Microsoft.Win32.Registry]::LocalMachine.OpenSubKey($journalPath,$true)
    try {
        if ($key.GetValue($journalName) -cne $expected) { throw 'changed' }
        $key.DeleteValue($journalName)
        $key.Flush()
    } finally { $key.Dispose() }
}
";
        private const string Enable = CheckDomain + Recovery + @"
if ($state.Tag -eq 'altered') { throw 'altered' }
if ($state.Local -eq 'none' -and $state.Effective -eq 'none') {
    $nonce=[Guid]::NewGuid().ToString('D')
    $plan='add|'+$nonce
} elseif ($state.Tag -eq 'owned' -and $state.Local -eq 'family' -and $state.Effective -eq 'family' -and
          (Test-PlainRoot $state.LocalRoot) -and
          ($state.LocalRoot.NameServers -join ',') -ceq ($state.Root.NameServers -join ',')) {
    $plan='replace|'+$state.LocalRoot.Name+'|'+($state.LocalRoot.NameServers -join ',')+'|'+(Get-LabelHash $state.LocalRoot)
} else { throw 'existing' }
Save-SitrPlan $plan
try {
    $fresh=Read-SitrPolicy
    if ($fresh.Saved -cne $plan -or !$fresh.Recovery -or $fresh.Recovery.Applied -or
        $fresh.Local -ne $state.Local -or $fresh.Effective -ne $state.Effective -or
        $fresh.Tag -ne $state.Tag) { throw 'changed' }
    if ($fresh.Recovery.Mode -eq 'add') {
        $null=DnsClient\Add-DnsClientNrptRule -Namespace '.' -NameServers $loop -NameEncoding Disable -DisplayName $tripleTitle -Comment ($prefix+$nonce) -Confirm:$false
    } else {
        if (($fresh.Root.NameServers -join ',') -cne ($fresh.Recovery.Original -join ',')) { throw 'changed' }
        $null=DnsClient\Set-DnsClientNrptRule -Name $fresh.Recovery.Id -NameServers $loop -Confirm:$false
    }
    $null=DnsClient\Clear-DnsClientCache
    for ($i=0; $i -lt 12; $i++) {
        $state=Read-SitrPolicy
        if ($state.Saved -cne $plan) { throw 'changed' }
        if ($state.Triple -eq 'active') { break }
        [Threading.Thread]::Sleep(200)
    }
    if ($state.Triple -ne 'active') { throw 'not applied' }
} catch {
    Undo-SitrTriple $plan
    throw
}
";
        private const string Disable = Recovery + @"
if ($state.Triple -ne 'off') { Undo-SitrTriple $state.Saved }
$state=Read-SitrPolicy
if ($state.Triple -ne 'off' -or $state.UsesLoop) { throw 'still local' }
";
        private const string Report = @"
[Console]::WriteLine('SITR2|'+$state.Effective+'|'+$state.Local+'|'+$state.Tag+'|'+$state.Triple+'|'+$state.Exceptions.ToString([Globalization.CultureInfo]::InvariantCulture))
";

        private static PcDns Run(Operation operation)
        {
            if (operation == Operation.Read) return Invoke(operation);
            using (var gate = new Mutex(false, @"Global\Sitr.Nrpt.871c3422-1ba2-401c-aa84-f612dc484da6")) {
                try {
                    if (!gate.WaitOne(5000)) throw new InvalidOperationException(I18n.T("انتظر انتهاء تعديل سياسة أسماء النطاقات وأعد المحاولة."));
                } catch (AbandonedMutexException) { /* Re-read the persisted state on recovery. */ }
                try { return Invoke(operation); }
                finally { gate.ReleaseMutex(); }
            }
        }

        private static PcDns Invoke(Operation operation)
        {
            string folder = Environment.Is64BitOperatingSystem && !Environment.Is64BitProcess
                ? Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.Windows), "Sysnative")
                : Environment.SystemDirectory;
            string home = Path.Combine(folder, @"WindowsPowerShell\v1.0");
            string action = operation == Operation.Install ? Add : operation == Operation.Restore ? Remove :
                operation == Operation.EnableTriple ? Enable : operation == Operation.DisableTriple ? Disable : "";
            string args = "-NoLogo -NoProfile -NonInteractive -Command \"try {" +
                Inspect + action + Report + "} catch { exit 1 }\"";
            var start = new ProcessStartInfo(Path.Combine(home, "powershell.exe"), args) {
                CreateNoWindow = true, UseShellExecute = false, WorkingDirectory = home,
                RedirectStandardOutput = true, RedirectStandardError = true
            };
            start.EnvironmentVariables["PSModulePath"] = Path.Combine(home, "Modules");
            start.EnvironmentVariables["PATH"] = folder + ";" + home;
            using (Process child = Process.Start(start)) {
                var output = child.StandardOutput.ReadToEndAsync();
                var error = child.StandardError.ReadToEndAsync();
                if (!child.WaitForExit(25000)) {
                    try { child.Kill(); } catch (InvalidOperationException) { }
                    child.WaitForExit(2000);
                    throw new TimeoutException(I18n.T("تأخر ردّ ويندوز. أعد فحص حالة الحماية."));
                }
                if (!Task.WaitAll(new Task[] { output, error }, 3000) || child.ExitCode != 0 || error.Result.Length != 0)
                    throw new InvalidOperationException(I18n.T("تعذّر التحقّق من سياسة أسماء النطاقات في ويندوز أو تنفيذ الطلب بأمان."));
                return Parse(output.Result);
            }
        }
    }
}
