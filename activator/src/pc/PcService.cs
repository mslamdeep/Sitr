using System;
using System.ComponentModel;
using System.Diagnostics;
using System.IO;
using System.Reflection;
using System.Runtime.InteropServices;
using System.Security.Cryptography;
using System.ServiceProcess;
using Microsoft.Win32;

namespace Sitr.Activation
{
    internal enum PcEngine { Absent, FileOnly, Stopped, Running, Foreign, RunningDifferent, RunningOlder, StoppedOlder }

    // This module is only installed by the explicitly confirmed three-provider option.
    // The ordinary family policy and browser rules need no resident process.
    internal static class PcService {
        private const string Name="SitrFamilyDNS";
        private const string Account=@"NT AUTHORITY\LocalService";
        private const string Stamp=@"SOFTWARE\Sitr\ResolverV1";
        private const string ServiceKey=@"SYSTEM\CurrentControlSet\Services\"+Name;
        private static readonly string Folder=Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.ProgramFiles),"Sitr");
        private static readonly string Binary=Path.Combine(Folder,"SitrFamilyDNS.exe");
        private static string Image { get {return "\""+Binary+"\" --service";} }
        private static readonly TimeSpan Wait=TimeSpan.FromSeconds(16);
        private static Stream Payload() {return Assembly.GetExecutingAssembly().GetManifestResourceStream("Sitr.dns");}
        private static readonly Lazy<string> PayloadDigest = new Lazy<string>(() => Hash(Payload()));
        // VERSIONINFO can signal an older build. Only these verified digests
        // qualify for replacement after the service and owner checks pass.
        private const string LegacyDigest = "0B23BFD41C592FC3A6C6B0FBC28EA7492B725AECBFB891CFBA1E39AFB9376177";
        private const string Resolver117Digest = "25AFE955F8239F3EAEEC26E3A545557128528F681095F1A841A9761040854155";
        // 1.20 and the 1.21 preview both carried a service labelled 1.18.0.0.
        private const string Resolver118Digest = "D78E8AB9F556C4BE0F0042762A7B2F46A75D36FC681A00BF4C8B66B1CF02A3F4";
        private const string Resolver121Preview = "F57C9B245243F3FA58E3EB80AA3C208CD87A42FABA0DF20119BDE3546DC71DA5";
        internal static bool IsPreviousRelease(string digest) {
            return digest==LegacyDigest || digest==Resolver117Digest || digest==Resolver118Digest || digest==Resolver121Preview;
        }
        internal static PcEngine InstalledState(bool running, string digest, string expected,
                string product, string originalName, string fileVersion) {
            if(digest==expected)return running?PcEngine.Running:PcEngine.Stopped;
            Version version;
            bool old=IsPreviousRelease(digest) ||
                (product=="Sitr" && originalName=="SitrFamilyDNS.exe" &&
                 Version.TryParse(fileVersion,out version) && version < FilterRelease.FirstResolver);
            if(old)return running?PcEngine.RunningOlder:PcEngine.StoppedOlder;
            return running?PcEngine.RunningDifferent:PcEngine.Stopped;
        }
        private static string Hash(Stream file) {
            using(file)using(var sha=SHA256.Create())return BitConverter.ToString(sha.ComputeHash(file)).Replace("-","");
        }
        private static bool Redirected(string path) {
            return (File.GetAttributes(path)&FileAttributes.ReparsePoint)!=0;
        }
        internal static PcEngine Inspect() {
            bool legacy;
            return Inspect(out legacy);
        }
        internal static PcEngine Inspect(out bool legacy) {
            legacy=false;
            if(!Environment.Is64BitProcess || !Path.IsPathRooted(Folder) ||
               (Directory.Exists(Folder) && Redirected(Folder)))return PcEngine.Foreign;
            using(var service=Registry.LocalMachine.OpenSubKey(ServiceKey))
            using(var marker=Registry.LocalMachine.OpenSubKey(Stamp)) {
                if(!File.Exists(Binary))return service==null?PcEngine.Absent:PcEngine.Foreign;
                if(Redirected(Binary) || marker==null)return PcEngine.Foreign;
                string installed=Hash(File.OpenRead(Binary));
                // During replacement the file and registry cannot commit atomically.
                // Accept only a transition between a pinned release and this payload.
                var current=marker.GetValue("Digest") as string;
                if(current!=installed && !(IsReleasePair(current,installed) &&
                   Object.Equals(marker.GetValue("PendingDigest"),installed)))return PcEngine.Foreign;
                if(service==null)return PcEngine.FileOnly;
                if(!String.Equals(service.GetValue("ImagePath",null,RegistryValueOptions.DoNotExpandEnvironmentNames) as string,
                       Image,StringComparison.OrdinalIgnoreCase) ||
                   !String.Equals(service.GetValue("ObjectName") as string,Account,StringComparison.OrdinalIgnoreCase) ||
                   !Object.Equals(service.GetValue("Type"),16))return PcEngine.Foreign;
                using(var control=new ServiceController(Name)) {
                    var meta=FileVersionInfo.GetVersionInfo(Binary);
                    var status=control.Status;
                    legacy=IsPreviousRelease(installed) && current==installed && installed!=PayloadDigest.Value &&
                        (status==ServiceControllerStatus.Running || status==ServiceControllerStatus.Stopped);
                    return InstalledState(status==ServiceControllerStatus.Running,
                        installed,PayloadDigest.Value,meta.ProductName,meta.OriginalFilename,meta.FileVersion);
                }
            }
        }

        [DllImport("advapi32.dll",CharSet=CharSet.Unicode,SetLastError=true)]
        private static extern IntPtr OpenSCManager(string machine,string database,uint access);
        [DllImport("advapi32.dll",CharSet=CharSet.Unicode,SetLastError=true)]
        private static extern IntPtr CreateService(IntPtr scm,string name,string display,uint rights,uint type,
            uint start,uint error,string path,string group,IntPtr tag,string dependencies,string user,string password);
        [DllImport("advapi32.dll",CharSet=CharSet.Unicode,SetLastError=true)]
        private static extern IntPtr OpenService(IntPtr scm,string name,uint access);
        [DllImport("advapi32.dll",SetLastError=true)]
        private static extern bool DeleteService(IntPtr service);
        [DllImport("advapi32.dll")]
        private static extern bool CloseServiceHandle(IntPtr handle);

        private static void Register(bool add) {
            IntPtr manager=OpenSCManager(null,null,add?3u:1u);
            if(manager==IntPtr.Zero)throw new Win32Exception(Marshal.GetLastWin32Error());
            try {
                IntPtr service=add?CreateService(manager,Name,"Sitr - Family DNS",4,16,2,1,Image,
                        null,IntPtr.Zero,null,Account,null):OpenService(manager,Name,0x10000);
                if(service==IntPtr.Zero)throw new Win32Exception(Marshal.GetLastWin32Error());
                try {
                    if(!add && !DeleteService(service))throw new Win32Exception(Marshal.GetLastWin32Error());
                } finally { CloseServiceHandle(service); }
            } finally { CloseServiceHandle(manager); }
        }
        private static bool Command(string file,string args,int timeout) {
            var start=new ProcessStartInfo(file,args) {
                UseShellExecute=false,CreateNoWindow=true,WorkingDirectory=Environment.SystemDirectory
            };
            using(var child=Process.Start(start)) {
                if(child.WaitForExit(timeout))return child.ExitCode==0;
                try {child.Kill();}catch(InvalidOperationException){}
                return false;
            }
        }

        internal static bool IsReleasePair(string a,string b) {
            return a!=b && ((IsPreviousRelease(a) && b==PayloadDigest.Value) ||
                (a==PayloadDigest.Value && IsPreviousRelease(b)));
        }

        // Stage on the same volume, check the exact bytes before executing, and
        // keep the live resolver running until the provider checks have passed.
        private static string Prepare(Stream input,string digest,bool probe) {
            string path=Path.Combine(Folder,Guid.NewGuid().ToString("N")+".exe");
            using(input)using(var output=new FileStream(path,FileMode.CreateNew,FileAccess.Write,FileShare.None)) {
                try {input.CopyTo(output);output.Flush(true);}
                catch {output.Dispose();File.Delete(path);throw;}
            }
            try {
                using(var locked=File.OpenRead(path)) {
                    if(Redirected(Folder) || Redirected(path) || Hash(File.OpenRead(path))!=digest)
                        throw new InvalidOperationException();
                    if(probe && !Command(path,"--probe",12000))
                        throw new InvalidOperationException(I18n.T("تعذّر تأكيد عمل الفحص الثلاثي. أعد الفحص، وإذا استمرت المشكلة فراجع مسؤول ويندوز."));
                }
                return path;
            } catch {File.Delete(path);throw;}
        }
        private static void StopForUpdate(ServiceController service) {
            service.Refresh();
            if(service.DependentServices.Length!=0)throw new InvalidOperationException(
                I18n.T("توجد خدمات أخرى تعتمد على سِتر. لم نوقفها."));
            if(service.Status==ServiceControllerStatus.Running)service.Stop();
            else if(service.Status!=ServiceControllerStatus.Stopped && service.Status!=ServiceControllerStatus.StopPending)
                throw new InvalidOperationException();
            service.WaitForStatus(ServiceControllerStatus.Stopped,Wait);
        }
        private static void ReplaceStopped(RegistryKey marker,string path,string from,string to) {
            if(!IsReleasePair(from,to) || Inspect()!=(IsPreviousRelease(from)?PcEngine.StoppedOlder:PcEngine.Stopped) ||
               Hash(File.OpenRead(Binary))!=from || Redirected(path) || Hash(File.OpenRead(path))!=to)
                throw new InvalidOperationException();
            marker.SetValue("PendingDigest",to);
            // SCM can report STOPPED just before the process releases its image.
            for(int attempt=0;;attempt++) {
                try {File.Replace(path,Binary,null);break;}
                catch(IOException ex) {
                    if(attempt>=10 || (ex.HResult & 0xffff)!=32)throw;
                    System.Threading.Thread.Sleep(100);
                    if(Redirected(Folder) || Redirected(Binary) || Redirected(path) ||
                       Hash(File.OpenRead(Binary))!=from || Hash(File.OpenRead(path))!=to)
                        throw new InvalidOperationException();
                }
            }
            marker.SetValue("Digest",to);
            marker.DeleteValue("PendingDigest",false);
        }
        private static void RunChecked(ServiceController service,string expected) {
            bool previous=IsPreviousRelease(expected);
            using(var locked=File.OpenRead(Binary)) {
                if((!previous && expected!=PayloadDigest.Value) ||
                   Inspect()!=(previous?PcEngine.StoppedOlder:PcEngine.Stopped) || Hash(File.OpenRead(Binary))!=expected)
                    throw new InvalidOperationException();
                if(previous)service.Start();
                else service.Start(new[]{"verify"});
                service.WaitForStatus(ServiceControllerStatus.Running,Wait);
            }
        }
        // No changes to the DNS policy or SCM registration. Keep the validated
        // previous payload only in memory for recovery from a failed restart.
        internal static void Update(Func<bool> verify) {
            bool legacy;
            var state=Inspect(out legacy);
            if(!legacy)throw new InvalidOperationException();
            byte[] old=File.ReadAllBytes(Binary);
            string original=Hash(new MemoryStream(old));
            if(!IsReleasePair(original,PayloadDigest.Value))throw new InvalidOperationException();
            using(var marker=Registry.LocalMachine.OpenSubKey(Stamp,true))
            using(var service=new ServiceController(Name)) {
                if(marker==null)throw new InvalidOperationException();
                string prepared=Prepare(Payload(),PayloadDigest.Value,true);
                try {
                    if(!PcStatus.ActiveTriple(PcNetwork.Read()) || Inspect(out legacy)!=state || !legacy ||
                       !Object.Equals(marker.GetValue("Digest"),original))
                        throw new InvalidOperationException(I18n.T("تغيّرت إعدادات الخدمة. أعد الفحص أولًا."));
                    try {
                        StopForUpdate(service);
                        ReplaceStopped(marker,prepared,original,PayloadDigest.Value);
                        RunChecked(service,PayloadDigest.Value);
                        if(!verify())throw new InvalidOperationException(
                            I18n.T("لم يكتمل تحديث القواعد. أعد فحص الحماية للتحقّق من الإعدادات."));
                    } catch {
                        var now=Inspect();
                        if((now==PcEngine.Running || now==PcEngine.Stopped) && Hash(File.OpenRead(Binary))==PayloadDigest.Value) {
                            string restore=Prepare(new MemoryStream(old),original,false);
                            try {
                                StopForUpdate(service);
                                ReplaceStopped(marker,restore,PayloadDigest.Value,original);
                            } finally {File.Delete(restore);}
                        }
                        if(Inspect(out legacy)==PcEngine.StoppedOlder && legacy && Object.Equals(marker.GetValue("Digest"),original)) {
                            if(state==PcEngine.RunningOlder)RunChecked(service,original);
                            marker.DeleteValue("PendingDigest",false);
                        }
                        throw;
                    }
                } finally {File.Delete(prepared);}
            }
        }

        internal static void Start() {
            var state=Inspect();
            if(state==PcEngine.Foreign)throw new InvalidOperationException(I18n.T("وجدنا خدمة أو ملفًا آخر بنفس الاسم. لم نغيّره."));
            string expected=PayloadDigest.Value;
            if(state==PcEngine.Absent) {
                Directory.CreateDirectory(Folder);
                if(Redirected(Folder))throw new InvalidOperationException(I18n.T("مسار خدمة سِتر غير صالح."));
                using(var key=Registry.LocalMachine.CreateSubKey(Stamp))key.SetValue("Digest",expected);
                using(var input=Payload())
                using(var file=new FileStream(Binary,FileMode.CreateNew,FileAccess.Write,FileShare.None)) {
                    try { input.CopyTo(file);file.Flush(true); }
                    catch { file.Dispose(); File.Delete(Binary); throw; }
                }
            }
            // Never execute a pre-existing file on the strength of its name or registry entry.
            using(var file=File.Open(Binary,FileMode.Open,FileAccess.Read,FileShare.Read)) {
                using(var sha=SHA256.Create())if(BitConverter.ToString(sha.ComputeHash(file)).Replace("-","")!=expected)
                    throw new InvalidOperationException(I18n.T("إصدار الخدمة مختلف. راجع مسؤول ويندوز للتحقق من خدمة سِتر."));
                if(Inspect()==PcEngine.FileOnly)Register(true);
                if(Inspect()!=PcEngine.Stopped && Inspect()!=PcEngine.Running)throw new InvalidOperationException();
                using(var control=new ServiceController(Name)) {
                    if(control.Status!=ServiceControllerStatus.Stopped)throw new InvalidOperationException();
                    control.Start(new[]{"verify"});
                    try {control.WaitForStatus(ServiceControllerStatus.Running,Wait);}
                    catch(System.ServiceProcess.TimeoutException) {
                        throw new InvalidOperationException(I18n.T("تعذّر تأكيد اتصال المزوّدين الثلاثة أو تشغيل الخدمة. لم نحوّل DNS إليها."));
                    }
                }
                string sc=Path.Combine(Environment.SystemDirectory,"sc.exe");
                if(!Command(sc,"failure "+Name+" reset= 86400 actions= restart/5000/restart/15000/restart/30000",9000)
                    || !Command(sc,"failureflag "+Name+" 1",9000))
                    throw new InvalidOperationException(I18n.T("تعذّر تأمين إعادة تشغيل الخدمة."));
            }
        }
        // Caller has already restored the DNS route and verified it no longer needs this listener.
        internal static void Remove() {
            PcEngine state=Inspect();
            if(state==PcEngine.Absent)return;
            if(state==PcEngine.Foreign)throw new InvalidOperationException(I18n.T("تغيّرت خدمة الفحص. لم نحذفها."));
            if(state!=PcEngine.FileOnly) {
                using(var control=new ServiceController(Name)) {
                    if(control.DependentServices.Length!=0)
                        throw new InvalidOperationException(I18n.T("توجد خدمات أخرى تعتمد على سِتر. لم نوقفها."));
                    if(control.Status!=ServiceControllerStatus.Stopped) {
                        if(control.Status!=ServiceControllerStatus.StopPending)control.Stop();
                        control.WaitForStatus(ServiceControllerStatus.Stopped,Wait);
                    }
                }
                Register(false);
                for(int i=0;i<30;i++) {
                    using(var key=Registry.LocalMachine.OpenSubKey(ServiceKey)) if(key==null)break;
                    System.Threading.Thread.Sleep(100);
                }
            }
            if(Inspect()!=PcEngine.FileOnly)throw new InvalidOperationException(I18n.T("تعذّر التراجع عن التثبيت غير المكتمل. أعد فحص الحماية."));
            File.Delete(Binary);
            using(var key=Registry.LocalMachine.OpenSubKey(Stamp,true))if(key!=null)key.DeleteValue("Digest",false);
        }
    }
}
