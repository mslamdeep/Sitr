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
    internal enum PcEngine { Absent, FileOnly, Stopped, Running, Foreign }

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
        private static string Hash(Stream file) {
            using(file)using(var sha=SHA256.Create())return BitConverter.ToString(sha.ComputeHash(file)).Replace("-","");
        }
        private static bool Redirected(string path) {
            return (File.GetAttributes(path)&FileAttributes.ReparsePoint)!=0;
        }
        internal static PcEngine Inspect() {
            if(!Environment.Is64BitProcess || !Path.IsPathRooted(Folder) ||
               (Directory.Exists(Folder) && Redirected(Folder)))return PcEngine.Foreign;
            using(var service=Registry.LocalMachine.OpenSubKey(ServiceKey))
            using(var marker=Registry.LocalMachine.OpenSubKey(Stamp)) {
                if(!File.Exists(Binary))return service==null?PcEngine.Absent:PcEngine.Foreign;
                if(Redirected(Binary) || marker==null ||
                   !Object.Equals(marker.GetValue("Digest"),Hash(File.OpenRead(Binary))))return PcEngine.Foreign;
                if(service==null)return PcEngine.FileOnly;
                if(!String.Equals(service.GetValue("ImagePath",null,RegistryValueOptions.DoNotExpandEnvironmentNames) as string,
                       Image,StringComparison.OrdinalIgnoreCase) ||
                   !String.Equals(service.GetValue("ObjectName") as string,Account,StringComparison.OrdinalIgnoreCase) ||
                   !Object.Equals(service.GetValue("Type"),16))return PcEngine.Foreign;
                using(var control=new ServiceController(Name))
                    return control.Status==ServiceControllerStatus.Running?PcEngine.Running:PcEngine.Stopped;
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

        internal static void Start() {
            var state=Inspect();
            if(state==PcEngine.Foreign)throw new InvalidOperationException(I18n.T("وجدنا خدمة أو ملفًا آخر بنفس الاسم. لم نغيّره."));
            string expected=Hash(Payload());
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
