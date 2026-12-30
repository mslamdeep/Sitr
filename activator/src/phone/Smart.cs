using System;
using System.Collections.Generic;
using System.Linq;
using System.Threading.Tasks;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Threading;
using System.Diagnostics;
using System.IO;
using System.Runtime.InteropServices;

namespace Sitr.Activation
{
    internal enum PhonePanel { Accounts, Users, Vpn }
    internal enum PhoneRecovery { Rescan, UpdateAssistant, Users, Accounts }
    internal sealed partial class Activation
    {
        // A scan may notify an existing setup guide. This isn't a follow-up session,
        // and grants neither read access to protection state nor device management.
        internal void SignalGuide(Inspection f) {
            if(!f.EligibleUser || f.Package!=PackageState.Current || f.Owner==OwnerKind.Sitr) return;
            CheckSession(f);
            var api=adb as Bridge;
            string hint=f.Route==Plan.Blocked ? "guide_blocked" : "guide";
            if(api!=null && api.HasWireless)hint+="_wifi";
            adb.Send(f.Device,CallStatus+hint,5000);
        }

        internal bool ShowPanel(Inspection f,PhonePanel panel) {
            if(panel==PhonePanel.Accounts) { OpenAccounts(f); return true; }
            if(!f.EligibleUser) throw new InvalidOperationException(Again);
            string action;
            switch(panel) {
                case PhonePanel.Users:
                    if(f.Users<2) throw new InvalidOperationException(Again);
                    action="USER_SETTINGS";break;
                case PhonePanel.Vpn:
                    if(!f.CheckVpn) throw new InvalidOperationException(Again);
                    action="VPN_SETTINGS";break;
                default:throw new InvalidOperationException(Again);
            }
            CheckSession(f);
            if(Opened(adb.Send(f.Device,"shell am start --user 0 -a android.settings."+action,10000))) return true;
            CheckSession(f);
            adb.Send(f.Device,"shell am start --user 0 -a android.settings.SETTINGS",6000);
            return false;
        }
    }

    internal sealed partial class AssistantWindow
    {
        private Action ResumeTools;

        // No pairing or discovery of remote devices from the start page.
        [DllImport("cfgmgr32.dll",CharSet=CharSet.Unicode,ExactSpelling=true)]
        private static extern uint CM_Get_Device_Interface_List_SizeW(out uint length,ref Guid kind,IntPtr id,uint flags);
        private static bool HasAndroidInterface() {
            Guid kind=new Guid("F72FE0D4-CBCB-407D-8814-9ED673D0DD6B");
            uint length;
            try { return CM_Get_Device_Interface_List_SizeW(out length,ref kind,IntPtr.Zero,0)==0 && length>1; }
            catch(DllNotFoundException) { return false; }
            catch(EntryPointNotFoundException) { return false; }
        }
        internal static bool WaitingForUsbPermission(Target t) {
            return !t.Virtual && !t.Ambiguous && !t.Serial.Contains(":") &&
                !t.Serial.Contains("_adb-tls-") && (t.State=="unauthorized" || t.State=="authorizing");
        }
        internal static PhoneRecovery BlockedAction(Inspection f) {
            if(f.Route!=Plan.Blocked || !f.EligibleUser)return PhoneRecovery.Rescan;
            if(f.Package==PackageState.Newer || f.Package==PackageState.Unrecognized ||
                    (f.FilterUpdatePending && !f.FilterUpdateBundled))return PhoneRecovery.UpdateAssistant;
            if(!f.Admin || f.Owner!=OwnerKind.None || f.Package==PackageState.NotChecked)return PhoneRecovery.Rescan;
            if(f.Users>1)return PhoneRecovery.Users;
            return f.Users==1 && f.CanOpenAccounts?PhoneRecovery.Accounts:PhoneRecovery.Rescan;
        }
        private void WatchConnectedVersion(TextBlock notice,Action<Inspection> preview) {
            string initial=notice.Text, path=toolsPath;
            Bridge usb=null;
            Activation reader=null;
            Target offered=null;
            Action check=()=>{
                if(offered==null){StartSmart();return;}
                Remember(2);
                toolsPath=path;bridge=usb;
                Scan(offered);
            };
            var start=ActionButton(I18n.T("فحص الهاتف"),check,true);
            var update=ActionButton(I18n.T("تحديث سِتر ")+Activation.Version,check,true);
            update.Visibility=Visibility.Collapsed;
            footer.Text=I18n.T("التصحيح يمنح صلاحيات واسعة. اسمح لحاسوب تثق به فقط.");
            // Preview only one already-authorized USB phone. A full scan and fresh
            // approval are still required, even if a different phone is plugged in.
            Watch<Inspection>(5,()=>{
                try {
                    if(!HasAndroidInterface())return null;
                    if(usb==null) {
                        path=path!=null && GoogleTools.Trusted(path)?path:GoogleTools.Find();
                        if(path==null)return null;
                        usb=new Bridge(path);
                        reader=new Activation(usb);
                    }
                    var single=SinglePhone(usb.Devices());
                    if(single==null || single.Serial.Contains(":"))return null;
                    return reader.VersionPreview(single);
                } catch(Exception) { return null; }
            },phone=>{
                offered=phone==null?null:phone.Device;
                bool older=phone!=null && phone.Package==PackageState.Older;
                start.Visibility=older?Visibility.Collapsed:Visibility.Visible;
                update.Visibility=older?Visibility.Visible:Visibility.Collapsed;
                preview(phone);
                string message=phone==null ? initial : phone.Device.Label+"   •   "+PackageLabel(phone,false);
                if(notice.Text!=message)notice.Text=message;
                bool pending=phone!=null && phone.FilterUpdatePending;
                notice.FontWeight=pending?FontWeights.Bold:FontWeights.Normal;
                notice.Foreground=BrushOf(pending?"#804309":"#145747");
            },limited:false,immediate:true);
        }

        private void WatchVersion(Inspection report) {
            var reader=new Activation(bridge);
            Watch(8,()=>reader.VersionChange(report),current=>{
                if(current!=null)Review(current);
            },limited:false);
        }

        // A single local page marker. Never store the target, network, keys, consent or reports.
        private static string ProgressPath() {
            return Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData),"Sitr","activation.stage");
        }
        private static int LastPhoneStage() {
            try {
                var info=new FileInfo(ProgressPath());
                if(info.Exists && info.Length==1 && info.LastWriteTimeUtc>=DateTime.UtcNow.AddDays(-7)) {
                    string value=File.ReadAllText(info.FullName);
                    if(value=="2" || value=="3" || value=="4")return value[0]-'0';
                }
            } catch(IOException) { } catch(UnauthorizedAccessException) { }
            return 0;
        }
        private static string StartHint() {
            int last=LastPhoneStage();
            if(last!=0)return I18n.T("آخر خطوة «")+Stages[last-1]+I18n.T("». مرّر على الأيقونات للشرح.");
            return I18n.T("ابدأ من ضبط الهاتف. مرّر على الأيقونات أو اضغطها للشرح.");
        }
        private int lastStage;
        private void Remember(int step) {
            if(!IsVisible || step==lastStage)return;
            try {
                string file=ProgressPath();
                Directory.CreateDirectory(Path.GetDirectoryName(file));
                File.WriteAllText(file,step.ToString(System.Globalization.CultureInfo.InvariantCulture));
                lastStage=step;
            } catch(IOException) { } catch(UnauthorizedAccessException) { }
        }
        private readonly TextBlock railProgress=Txt("",15,"#C6E6DF",false);
        private static string Remaining(int stage) {
            return new[]{I18n.T("تبقّت ٣ خطوات"),I18n.T("تبقّت خطوتان"),I18n.T("تبقّت خطوة"),I18n.T("الخطوة الأخيرة")}[stage];
        }
        private DispatcherTimer watcher;
        private int watchGeneration;
        private void StopWatching() {
            ++watchGeneration;
            if(watcher!=null) watcher.Stop();
            watcher=null;
            if(closeDiscovery!=null) {
                Action close=closeDiscovery;
                closeDiscovery=null;
                close();
            }
        }

        // Timers are scoped to the current page. Replacing a page or closing invalidates
        // every delayed callback, including a completed scan waiting in the UI queue.
        private void Watch<T>(int seconds,Func<T> read,Action<T> update,bool limited=true,bool immediate=false) {
            StopWatching();
            int generationAtStart=watchGeneration;
            var timer=watcher=new DispatcherTimer { Interval=immediate?TimeSpan.FromMilliseconds(200):TimeSpan.FromSeconds(seconds) };
            var age=Stopwatch.StartNew();
            timer.Tick+=async (s,e)=>{
                timer.Stop();
                if(working || ending || generationAtStart!=watchGeneration) return;
                if(limited && age.Elapsed>=TimeSpan.FromMinutes(10)) {
                    footer.Text=I18n.T("توقّف الفحص التلقائي. اختر «إعادة الفحص» للمتابعة."); return;
                }
                T value;
                try { value=await Task.Run(read); }
                catch(Exception) {
                    if(generationAtStart==watchGeneration && !ending)
                        ConnectionFailure(I18n.T("توقّفت المتابعة. راجع اتصال الجهاز نفسه وأعد الفحص. لن ننقل موافقتك إلى جهاز آخر."));
                    return;
                }
                if(working || ending || generationAtStart!=watchGeneration) return;
                update(value);
                if(generationAtStart==watchGeneration) {
                    timer.Interval=TimeSpan.FromSeconds(seconds);
                    timer.Start();
                }
            };
            timer.Start();
        }
        private static bool SameList(List<Target> a,List<Target> b) {
            return a.Count==b.Count && a.Zip(b,(x,y)=>x.Serial==y.Serial && x.Transport==y.Transport &&
                x.State==y.State && x.Model==y.Model && x.Ambiguous==y.Ambiguous).All(s=>s);
        }
        internal static Target SinglePhone(List<Target> devices) {
            return devices.Count==1 && !devices[0].Virtual && devices[0].Ready ? devices[0] : null;
        }
        private bool autoSelect;
        private void StartSmart() { Remember(2);autoSelect=true; Detect(); }
        private void Recognize(List<Target> devices) {
            Target single=autoSelect ? SinglePhone(devices) : null;
            if(single!=null) { Scan(single); return; }
            if(devices.Count>1 || devices.Any(d=>d.Ready || d.Ambiguous))autoSelect=false;
            ShowDevices(devices);
            var api=bridge;
            Watch(3,()=>api.Devices(),found=>{
                if(SameList(devices,found))return;
                if(devices.Count>0 && (found.Count!=1 || devices[0].Serial!=found[0].Serial))autoSelect=false;
                Recognize(found);
            });
        }

        // A retry isn't a device change. Keep the verified wireless transport and
        // demand a new pairing if its identity has changed.
        private void RetryLink() {
            StopFollowUp();
            if(!WirelessActive) { Detect();return; }
            var api=bridge;
            Run(1,I18n.T("نتحقق من الاتصال اللاسلكي"),()=>{
                var devices=api.Devices();
                if(devices.Count!=1 || !devices[0].Ready)
                    throw new InvalidOperationException(I18n.T("لم نتأكّد من اتصال الهاتف. أعد الإقران."));
                return devices[0];
            },Scan,ConnectionFailure);
        }

        private void OnWirelessConnected(Bridge api,Target target) {
            bridge=api;
            autoSelect=false;
            Scan(target);
        }
        private bool ReleaseWifi(Action next) {
            if(!WirelessActive)return false;
            var closing=finishSession;
            Run(1,I18n.T("ننهي اتصال هذا الهاتف"),()=>{
                closing.Wait();
                return EndWireless();
            },ok=>{
                if(ok) next();
                else WirelessWarning(next);
            },error=>WirelessWarning(next));
            return true;
        }
        private void WirelessWarning(Action next) {
            Page(1,I18n.T("تحقّق من إغلاق الاتصال"),null);
            Tip(I18n.T("تعذّر تأكيد الفصل. من «التصحيح اللاسلكي» اختر هذا الكمبيوتر ثم «نسيان» وأوقف التصحيح."),true);
            ActionButton(I18n.T("إعادة المحاولة"),()=>{ if(!ReleaseWifi(next))next(); },true);
            ActionButton(I18n.T("إنهاء"),Close,false);
        }

        private void InspectPanel(Inspection f,PhonePanel panel) {
            var engine=new Activation(bridge);
            Run(1,I18n.T("نفتح الضبط على الهاتف"),()=>engine.ShowPanel(f,panel),opened=>{
                bool samsung=f.Model!=null && f.Model.StartsWith("samsung",StringComparison.OrdinalIgnoreCase);
                string title,tip;
                switch(panel) {
                    case PhonePanel.Accounts:
                        title=I18n.T("إدارة الحسابات");
                        tip=samsung?I18n.T("الضبط  ←  الحسابات والنسخ الاحتياطي  ←  إدارة الحسابات"):I18n.T("الضبط  ←  كلمات المرور والحسابات");
                        break;
                    case PhonePanel.Users:
                        title=f.SecureFolder?I18n.T("المجلد الآمن"):f.WorkProfile?I18n.T("ملف العمل"):I18n.T("المستخدمون");
                        tip=I18n.T("ابحث في الضبط عن «")+title+I18n.T("». راجع مسؤول الملف قبل أي تغيير.");
                        break;
                    case PhonePanel.Vpn:
                        title=I18n.T("الشبكة الخاصة VPN");
                        tip=samsung?I18n.T("الاتصالات  ←  المزيد من ضبط الاتصال  ←  VPN"):I18n.T("الشبكة والإنترنت  ←  VPN");
                        break;
                    default:throw new ArgumentOutOfRangeException("panel");
                }
                Page(1,I18n.T("راجع الهاتف"),Identity(f));
                Step(I18n.T("١"),title,(opened?"":I18n.T("افتح الضبط بنفسك. "))+tip,"phone");
                Step(I18n.T("٢"),I18n.T("نراجع الجاهزية تلقائيًا"),I18n.T("سنعود إلى النتيجة عند تغيّر الحالة. لن نثبّت شيئًا دون موافقتك."),"search");
                Tip(panel==PhonePanel.Accounts || panel==PhonePanel.Users?
                    I18n.T("لا تحذف حسابًا أو ملفًا. قد يكون التسجيل على جهاز جديد أنسب لك."):I18n.T("لا تغيّر إعدادًا يفرضه مدير آخر."),true);
                footer.Text=I18n.T("نعيد الفحص كل ٨ ثوانٍ لمدة تصل إلى ١٠ دقائق.");
                ActionButton(I18n.T("إعادة الفحص"),()=>Scan(f.Device),true);
                ActionButton(I18n.T("البداية"),Intro,false);
                Watch(8,()=>{
                    var current=engine.Scan(f.Device);
                    if(current.BootId==f.BootId && current.Model==f.Model && current.Route!=f.Route)
                        engine.SignalGuide(current);
                    return current;
                },current=>{
                    if(f.BootId!=current.BootId || f.Model!=current.Model) {
                        ConnectionFailure(I18n.T("تغيّرت جلسة الهاتف. تأكّد من الجهاز وأعد الفحص."));return;
                    }
                    if(f.Route!=current.Route || f.Accounts!=current.Accounts || f.Users!=current.Users ||
                        f.Owner!=current.Owner || f.Network!=current.Network || f.Package!=current.Package ||
                        f.InstalledDigest!=current.InstalledDigest ||
                        f.Primary!=current.Primary || f.WorkProfile!=current.WorkProfile || f.SecureFolder!=current.SecureFolder)
                        Review(current);
                });
            },ConnectionFailure);
        }
    }
}
