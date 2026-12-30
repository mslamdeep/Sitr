using System;
using System.Diagnostics;
using System.Text.RegularExpressions;
using System.Threading.Tasks;
using System.Windows;
using System.Windows.Automation;
using System.Windows.Controls;
using System.Windows.Threading;

namespace Sitr.Activation
{
    // A single row with a fixed status vocabulary. Never render raw tool output.
    internal sealed class SetupReading
    {
        internal bool Connected, Installed, Owner, FilterUpdatePending;
        internal bool WordUpdatePending { get {
            return Connected && Installed && Owner && Received && Words=="update";
        } }
        internal string Pin, Policy, Route, Probe, Words, InstalledVersion;
        internal bool SameStatus(SetupReading other) {
            return other!=null && Connected==other.Connected && Installed==other.Installed && InstalledVersion==other.InstalledVersion &&
                FilterUpdatePending==other.FilterUpdatePending && Owner==other.Owner && Pin==other.Pin &&
                Policy==other.Policy && Route==other.Route && Probe==other.Probe && Words==other.Words;
        }
        internal bool Received { get { return Pin!=null; } }
        internal bool Protected { get {
            return Connected && Installed && Owner && Pin=="ready" && Policy=="locked"
                && Route=="dns" && Probe=="pass";
        } }
        // Search policies are optional. An incomplete upgrade is not an intentional opt-out.
        internal bool ReadyToFinish { get { return Protected && (Words=="current" || Words=="off"); } }
        // A safe USB disconnect is separate from the displayed coverage of the browser rules.
        internal bool SitesAndRulesReady { get { return Protected && Words=="current" && !FilterUpdatePending; } }
        internal string CoverageTitle(bool usbConfirmed) {
            if(!Protected)return I18n.T("أكمل الإعداد على الهاتف");
            if(Words=="off")return DesktopText.SitesOnly;
            if(!SitesAndRulesReady)return I18n.T("راجع فلتر الكلمات");
            return usbConfirmed?I18n.T("اكتمل إعداد الهاتف"):I18n.T("حجب المواقع مفعّل");
        }
        internal bool CanRebuild { get {
            return Connected && Installed && Owner && (Pin=="ready" || Pin=="legacy") &&
                (Policy=="locked" || Policy=="partial" || Policy=="repair" ||
                 Policy=="legacy" || Policy=="oldvpn");
        } }
        internal void Parse(Reply response) {
            Pin=Policy=Route=Probe=Words=null;
            if(!response.Ok) return;
            // Never promote a v1 tunnel result to a verified system-DNS connection.
            Match row=Regex.Match(response.Text,
                @"\ARow:[ \t]*0[ \t]+progress=v2_(ready|legacy|none|unknown)_(locked|inherited|off|partial|legacy|oldvpn|repair|busy)_(dns|down|vpn)_(pass|testing|fail|unknown|bypass)\z",
                RegexOptions.CultureInvariant);
            if(!row.Success) return;
            Pin=row.Groups[1].Value;
            Policy=row.Groups[2].Value;
            Route=row.Groups[3].Value;
            Probe=row.Groups[4].Value;
            if(Probe=="pass" && (Pin!="ready" || Route!="dns" || Policy!="locked")) Probe="unknown";
        }
    }

    internal enum UsbFinish { Waiting, Checking, Manual, Confirmed, VerifyOnPhone }

    internal sealed partial class Activation
    {
        private const string StatusUri="content://app.sitr.local.setup/v2";
        internal const string CallStatus="shell content call --user 0 --uri "+StatusUri+" --method ";
        internal const string QueryStatus="shell content query --user 0 --uri "+StatusUri;
        internal const string QueryWords=QueryStatus+"/words";
        internal const string ReadUsb="shell settings get global adb_enabled";
        // Android may drop this same transport before the read-back. Do not retry
        // on a different transport, or infer success from a missing connection.
        internal const string CloseUsb=@"shell ""settings put global adb_enabled 0 && settings get global adb_enabled""";
        internal const string RebuildIntent="shell am start --user 0 -W --activity-single-top -a app.sitr.local.REBUILD -n app.sitr.local/.MainActivity";

        private void CheckSession(Inspection f) {
            VerifyTarget(f.Device);
            if(BootSession(f.Device)!=f.BootId || Read(f.Device,"am get-current-user")!="0")
                throw new InvalidOperationException(Again);
        }
        private static bool Acknowledged(Reply reply) {
            return reply.Ok && Regex.IsMatch(reply.Text,@"\AResult:\s*Bundle\[(?:\{\}|EMPTY_PARCEL|mParcelledData\.dataSize=0)\]\z");
        }
        private void StartStatus(Inspection f,bool assigned) {
            CheckSession(f);
            f.FollowConfirmed=Acknowledged(adb.Send(f.Device,CallStatus+(assigned?"assigned":"follow"),6000));
        }
        private bool CloseStatus(Inspection f) {
            f.FollowConfirmed=false;
            return Acknowledged(adb.Send(f.Device,CallStatus+"end",5000));
        }
        internal void EndStatus(Inspection f) {
            try {
                CheckSession(f);
                CloseStatus(f);
            } catch(Exception) { /* An unplugged phone expires the session locally. */ }
        }
        internal SetupReading ReadStatus(Inspection f,bool refresh) {
            CheckSession(f);
            var reading=new SetupReading {Connected=true};
            var t=f.Device;
            if(refresh) monitorPath=null;
            var package=new Inspection();
            package.Package=GetPackage(t,true,package);
            reading.Installed=package.Package==PackageState.Current;
            if(!reading.Installed) return reading;
            reading.InstalledVersion=package.InstalledVersion;
            reading.FilterUpdatePending=package.FilterUpdatePending;
            // A user-triggered hash may take long enough for a USB or wireless reconnection.
            if(refresh) CheckSession(f);
            reading.Owner=GetOwner(t)==OwnerKind.Sitr;
            if(!reading.Owner) return reading;
            // A read, including a forced re-hash, must never grant or extend consent.
            var reply=adb.Send(t,QueryStatus,6000);
            reading.Parse(reply);
            if(reading.Received && reading.Policy!="busy") {
                try {
                    var response=adb.Send(t,QueryWords,4000);
                    if(response.Ok) {
                        var choice=Regex.Match(response.Text,@"\ARow:[ \t]*0[ \t]+words=(off|missing|update|current|partial|conflict|unknown)\z");
                        if(choice.Success)reading.Words=choice.Groups[1].Value;
                    }
                } catch(InvalidOperationException) { /* Optional word policy check. */ }
            }
            CheckSession(f);
            return reading;
        }
        internal UsbFinish FinishUsb(Inspection f,SetupReading expected,Func<bool> stillApproved) {
            if(f==null || !f.FollowConfirmed || (f.Route!=Plan.Managed && f.Route!=Plan.Assign) ||
                    f.Device==null || f.Device.Virtual || !f.Device.Ready ||
                    f.Device.Serial.Contains(":") || f.Device.Serial.Contains("_adb-tls-") ||
                    expected==null || !expected.ReadyToFinish || !stillApproved())return UsbFinish.Manual;
            var phone=f.Device;
            if(!adb.OnlyUsb(phone))return UsbFinish.Manual;
            var current=ReadStatus(f,true);
            if(!current.ReadyToFinish || !current.SameStatus(expected))return UsbFinish.Waiting;
            var state=adb.Send(phone,ReadUsb,5000);
            if(!state.Ok || (state.Text!="1" && state.Text!="0"))return UsbFinish.Manual;
            CheckSession(f);
            if(!adb.OnlyUsb(phone) || !f.FollowConfirmed || !stillApproved())return UsbFinish.Manual;
            // End the short-lived status channel before cutting its only transport.
            // Consume the authorization even if the last command times out.
            try {
                if(!CloseStatus(f))return UsbFinish.VerifyOnPhone;
                if(state.Text=="0")return UsbFinish.Confirmed;
                CheckSession(f);
                if(!adb.OnlyUsb(phone) || !stillApproved())return UsbFinish.VerifyOnPhone;
                var reply=adb.Send(phone,CloseUsb,7000);
                return reply.Ok && reply.Text=="0" ? UsbFinish.Confirmed : UsbFinish.VerifyOnPhone;
            } catch(InvalidOperationException) { return UsbFinish.VerifyOnPhone; }
        }
        // A request to display the local confirmation only. Never grant a new session,
        // transmit a code or change a setting from Windows.
        internal bool OpenRebuild(Inspection f,SetupReading expected,Func<bool> stillApproved) {
            if(f==null || (f.Route!=Plan.Managed && f.Route!=Plan.Assign) ||
                    expected==null || !expected.CanRebuild || !stillApproved()) return false;
            var current=ReadStatus(f,true);
            if(!current.CanRebuild || current.Policy!=expected.Policy || current.Pin!=expected.Pin ||
                    !stillApproved()) return false;
            var opened=adb.Send(f.Device,RebuildIntent,15000);
            return Opened(opened) && Regex.IsMatch(opened.Text,@"(?m)^Status:[ \t]+ok[ \t]*\r?$") &&
                Regex.IsMatch(opened.Text,@"(?m)^Activity:[ \t]+app\.sitr\.local/(?:app\.sitr\.local)?\.MainActivity[ \t]*\r?$");
        }
        internal bool DeveloperSettings(Inspection f) {
            CheckSession(f);
            var r=adb.Send(f.Device,"shell am start --user 0 -W -a android.settings.APPLICATION_DEVELOPMENT_SETTINGS",9000);
            // Android can report success for a disabled activity which immediately exits.
            // Filter on the device: don't read any other app's foreground activity.
            if(Opened(r) && r.Text.Contains("Status: ok") &&
                !Regex.IsMatch(r.Text,"DisabledActivity|not enabled|not allowed",RegexOptions.IgnoreCase)) {
                System.Threading.Thread.Sleep(350);
                var visible=adb.Send(f.Device,"shell \"dumpsys activity activities | grep -Ei '(topResumedActivity|mResumedActivity).*Develop(ment|er)' | grep -Eio 'Develop(ment|er)'\"",6000);
                if(visible.Ok && Regex.IsMatch(visible.Text,@"(?i)\ADevelop(ment|er)\b")) return true;
            }
            CheckSession(f);
            adb.Send(f.Device,"shell am start --user 0 -a android.settings.SETTINGS",6000);
            return false;
        }
    }

    internal sealed partial class AssistantWindow
    {
        private readonly DispatcherTimer poll = new DispatcherTimer { Interval=TimeSpan.FromSeconds(5) };
        private Inspection following;
        private Activation monitor;
        private readonly Stopwatch elapsed = new Stopwatch();
        private bool readingStatus, manualStage;
        private int generation;
        private TextBlock nextInstruction;
        private Border followNote;
        private ContentControl followIcon;
        private Button openDeveloper, rebuild, finish, newSession;
        private int missedReadings;
        private Action afterRead;
        private bool openingRebuild, rebuildOpened;
        private string requestedPolicy;
        private TimeSpan rebuildHintUntil;
        private CheckBox manual;
        private SetupReading latest;
        private Expander phoneDetails;
        private StackPanel phoneDetailRows;
        private DateTime readAt;
        private bool settingsFallback, previousPass, ending;
        private UsbFinish usbFinish;
        private bool UsbEnded { get { return usbFinish==UsbFinish.Confirmed || usbFinish==UsbFinish.VerifyOnPhone; } }
        private Task finishSession=Task.FromResult(false);

        private string DisconnectTip { get { return WirelessActive ?
            I18n.T("من «التصحيح اللاسلكي» اختر هذا الحاسوب ثم «نسيان»، وأوقف التصحيح.") :
            I18n.T("أوقف تصحيح USB من خيارات المطوّر، ثم افصل الكابل."); } }

        private void StopFollowUp() {
            if(following==null) return;
            var f=following;
            var api=new Activation(bridge);
            following=null;monitor=null;generation++;
            poll.Stop();poll.Tick-=PollStatus;
            elapsed.Reset();
            readingStatus=openingRebuild=false;
            afterRead=null;missedReadings=0;
            requestedPolicy=null;
            // Even a pending read, an expired status or a failed poll must be closed.
            // EndStatus verifies the original transport, boot and active user before sending.
            if(bridge!=null && !UsbEnded) finishSession=Task.Run(()=>api.EndStatus(f));
            usbFinish=UsbFinish.Waiting;
            latest=null;
        }
        private async void FinishWindow(object sender,System.ComponentModel.CancelEventArgs e) {
            if(e.Cancel || ending) return;
            StopWatching();
            StopFollowUp();
            if(finishSession.IsCompleted && !WirelessActive) return;
            e.Cancel=true;ending=true;IsEnabled=false;
            footer.Text=I18n.T("نوقف متابعة الإعداد…");
            await Task.Yield();
            await finishSession;
            if(WirelessActive) {
                bool disconnected=false;
                try { disconnected=await Task.Run(()=>EndWireless()); } catch(Exception) { }
                if(!disconnected) MessageBox.Show(this,I18n.T("لم نتأكّد من انقطاع الاتصال. اختر «نسيان» لهذا الكمبيوتر وأوقف التصحيح اللاسلكي على هاتفك."),I18n.T("سِتر"));
            }
            Close();
        }
        private void FollowUp(Inspection f) {
            Remember(4);
            Page(3,I18n.T("أكمل الإعداد على الهاتف"),null);
            monitor=new Activation(bridge);
            following=f;
            manualStage=settingsFallback=previousPass=false;
            usbFinish=!WirelessActive && !f.Device.Virtual && f.FollowConfirmed ? UsbFinish.Waiting : UsbFinish.Manual;
            readAt=DateTime.UtcNow;
            generation++;elapsed.Restart();
            latest=null;
            followNote=PanelBox(Soft,13);
            followNote.Margin=new Thickness(0,9,0,0);
            followNote.Padding=new Thickness(14,11,14,11);
            var guideRow=Columns(32);
            followIcon=new ContentControl{Focusable=false,VerticalContentAlignment=VerticalAlignment.Center};
            At(guideRow,followIcon,0);
            nextInstruction=Txt("",17,Ink,true);
            At(guideRow,nextInstruction,1);
            followNote.Child=guideRow;
            main.Children.Add(followNote);
            AutomationProperties.SetLiveSetting(nextInstruction,AutomationLiveSetting.Polite);
            manual=new CheckBox {
                Content=Txt(WirelessActive?I18n.T("نسيت الكمبيوتر وأوقفت التصحيح اللاسلكي."):I18n.T("أوقفت تصحيح USB على الهاتف."),16,Ink,true),
                Template=ConsentStyle(),Margin=new Thickness(0,9,0,0),
                HorizontalContentAlignment=HorizontalAlignment.Stretch,
                Cursor=System.Windows.Input.Cursors.Hand,Visibility=Visibility.Collapsed };
            AutomationProperties.SetName(manual,((TextBlock)manual.Content).Text);
            manual.Checked+=(s,e)=>{poll.Stop();afterRead=null;DisplayStatus();};
            manual.Unchecked+=(s,e)=>DisplayStatus();
            main.Children.Add(manual);
            BeginSummary(f);
            phoneDetailRows=new StackPanel();
            var detailsLabel=I18n.T("تفاصيل الحماية");
            phoneDetails=new Expander {
                Header=Txt(detailsLabel,16,Green,true), Content=phoneDetailRows,
                HorizontalContentAlignment=HorizontalAlignment.Stretch,
                Margin=new Thickness(0,9,0,0), Visibility=Visibility.Collapsed };
            AutomationProperties.SetName(phoneDetails,detailsLabel);
            main.Children.Add(phoneDetails);
            rebuild=ActionButton(I18n.T("إعادة بناء الحماية"),RequestRebuild,true);
            Explain(rebuild,I18n.T("إعادة بناء الحماية"),I18n.T("يفتح طلب تأكيد في سِتر لضبط الفلتر من جديد. أدخل الرمز على الهاتف فقط."));
            openDeveloper=ActionButton(I18n.T("خيارات المطوّر"),OpenDeveloper,false);
            Explain(openDeveloper,I18n.T("خيارات المطوّر"),I18n.T("يفتح الإعدادات على الهاتف لتوقف التصحيح يدويًا بعد الانتهاء."));
            newSession=ActionButton(I18n.T("جلسة جديدة"),RetryLink,true);
            Explain(newSession,I18n.T("جلسة جديدة"),I18n.T("نعيد فحص الهاتف ونطلب موافقتك من جديد."));
            finish=ActionButton(I18n.T("إنهاء"),Close,true);
            Link(I18n.T("فحص جهاز آخر"),Detect);
            displayInitial=true;
            poll.Tick+=PollStatus;
            poll.Start();
            DisplayStatus();
            FetchStatus(false);
        }
        private bool displayInitial;
        private static readonly TimeSpan WindowDuration=TimeSpan.FromMinutes(15);
        private void ExpireStatus() {
            poll.Stop();generation++;latest=null;afterRead=null;readingStatus=openingRebuild=false;displayInitial=false;
            DisplayStatus();
        }
        private void PollStatus(object sender,EventArgs e) {
            if(UsbEnded || usbFinish==UsbFinish.Checking)return;
            if(elapsed.Elapsed>=WindowDuration) { ExpireStatus();return; }
            if(readingStatus) {
                if(latest!=null && DateTime.UtcNow-readAt>TimeSpan.FromSeconds(14)) {
                    latest=null;DisplayStatus();
                }
                return;
            }
            FetchStatus(false);
        }
        private async void FetchStatus(bool refresh) {
            if(following==null || readingStatus || manual.IsChecked==true || UsbEnded) return;
            int token=generation;
            var f=following;
            var api=monitor;
            readingStatus=true;
            if(refresh) {
                latest=null;displayInitial=true;DisplayStatus();
            }
            SetupReading reading;
            Inspection changed=null;
            try {
                reading=await Task.Run(()=>{
                    var value=api.ReadStatus(f,refresh);
                    // The approved report may still describe the pre-install APK.
                    // A different release needs a fresh review with no prior consent.
                    if(!value.Installed || !value.Owner)changed=api.RescanSelected(f);
                    return value;
                });
            }
            catch(Exception) { reading=null; }
            if(token!=generation || following!=f) return;
            if(elapsed.Elapsed>=WindowDuration) { ExpireStatus();return; }
            readingStatus=false;
            if(manual.IsChecked==true)return;
            if(changed!=null) { Review(changed);return; }
            var pending=afterRead;
            afterRead=null;
            bool unchanged=reading!=null && reading.Received && reading.SameStatus(latest);
            displayInitial=false;
            readAt=DateTime.UtcNow;latest=reading;
            if(reading!=null && reading.Received) {
                previousPass=reading.Protected;
                missedReadings=0;
            } else if(++missedReadings>=3)poll.Stop();
            if(!unchanged || (requestedPolicy!=null && elapsed.Elapsed>=rebuildHintUntil))DisplayStatus();
            if(usbFinish==UsbFinish.Waiting && reading!=null && reading.ReadyToFinish && pending==null &&
                    requestedPolicy==null && !manualStage && !WirelessActive && !working && !ending) {
                poll.Stop();
                working=readingStatus=true;
                usbFinish=UsbFinish.Checking;
                DisplayStatus();
                try {
                    usbFinish=await Task.Run(()=>api.FinishUsb(f,reading,
                        ()=>System.Threading.Volatile.Read(ref generation)==token && elapsed.Elapsed<WindowDuration));
                } catch(Exception) {
                    usbFinish=f.FollowConfirmed?UsbFinish.Manual:UsbFinish.VerifyOnPhone;
                } finally {working=readingStatus=false;}
                if(token!=generation || following!=f)return;
                if(UsbEnded) {
                    elapsed.Stop();
                } else {
                    // The last verification changed or failed. Drop the earlier pass.
                    if(elapsed.Elapsed>=WindowDuration) {ExpireStatus();return;}
                    latest=null;displayInitial=true;poll.Start();
                }
                DisplayStatus();
                return;
            }
            if(pending!=null && reading!=null && reading.Received &&
                (unchanged || pending==(Action)OpenDeveloper))pending();
        }
        private async void RequestRebuild() {
            if(UsbEnded || working || following==null || latest==null || !latest.CanRebuild ||
                manual.IsChecked==true || elapsed.Elapsed>=WindowDuration) return;
            if(readingStatus) {afterRead=RequestRebuild;return;}
            int token=generation;
            var f=following;
            var expected=latest;
            var api=monitor;
            readingStatus=openingRebuild=true;
            requestedPolicy=null;
            DisplayStatus();
            bool opened=false;
            try {
                opened=await Task.Run(()=>api.OpenRebuild(f,expected,
                    ()=>System.Threading.Volatile.Read(ref generation)==token && elapsed.Elapsed<WindowDuration));
            } catch(Exception) { /* A lost connection must invalidate the previous status. */ }
            if(token!=generation || following!=f) return;
            if(elapsed.Elapsed>=WindowDuration) { ExpireStatus();return; }
            openingRebuild=readingStatus=false;
            requestedPolicy=expected.Policy;
            rebuildOpened=opened;
            rebuildHintUntil=elapsed.Elapsed+TimeSpan.FromSeconds(30);
            FetchStatus(true);
        }
        private async void OpenDeveloper() {
            if(UsbEnded || working || following==null || latest==null || !latest.Connected || elapsed.Elapsed>=WindowDuration)return;
            if(readingStatus) {afterRead=OpenDeveloper;return;}
            int token=generation;
            var f=following;
            var api=new Activation(bridge);
            manualStage=true;usbFinish=UsbFinish.Manual;readingStatus=true;DisplayStatus();
            bool opened=false;
            try { opened=await Task.Run(()=>api.DeveloperSettings(f)); }
            catch(Exception) { /* Fall back to manual navigation. */ }
            if(token!=generation || following!=f) return;
            if(elapsed.Elapsed>=WindowDuration) { ExpireStatus();return; }
            settingsFallback=!opened;
            readingStatus=false;DisplayStatus();
        }
        private void DisplayStatus() {
            if(following==null) return;
            bool checking=usbFinish==UsbFinish.Checking;
            bool confirmed=usbFinish==UsbFinish.Confirmed;
            bool verifyUsb=usbFinish==UsbFinish.VerifyOnPhone;
            bool ended=!UsbEnded && elapsed.Elapsed>=WindowDuration;
            var s=(!ended?latest:null) ?? new SetupReading();
            bool got=s.Received && s.Owner;
            bool locked=got && s.Policy=="locked";
            bool verified=s.Protected;
            bool off=manual.IsChecked==true;
            if(s.ReadyToFinish && (confirmed || off))Remember(0);
            PhoneComplete(s.SitesAndRulesReady && (confirmed || off));
            bool preparing=got && s.Policy=="busy";
            bool needsRepair=got && (s.Policy=="legacy" || s.Policy=="oldvpn" ||
                s.Policy=="repair" || s.Policy=="partial");
            bool externalVpn=got && !preparing && s.Policy!="oldvpn" && s.Route=="vpn";
            bool showRebuild=!checking && !UsbEnded && !off && !ended && s.CanRebuild;
            if(!displayInitial && (s.Policy!=requestedPolicy || elapsed.Elapsed>=rebuildHintUntil))
                requestedPolicy=null;
            bool missing=!s.Connected && !displayInitial && !readingStatus;
            bool reconnect=!checking && !UsbEnded && !off && (ended || !poll.IsEnabled);
            while(summary.Children.Count>1) summary.Children.RemoveAt(1);
            Row(I18n.T("اتصال الهاتف"),UsbEnded?I18n.T("انتهت المتابعة"):s.Connected?I18n.T("متصل"):displayInitial?I18n.T("جارٍ الفحص"):I18n.T("غير مؤكّد"),s.Connected,!s.Connected);
            Row(I18n.T("تطبيق سِتر"),s.Installed?I18n.T("المثبّت ")+
                (s.InstalledVersion ?? Activation.Version):I18n.T("غير مؤكّد"),s.Installed && !s.FilterUpdatePending,!s.Connected);
            if(s.FilterUpdatePending) Row(I18n.T("تحديث سِتر"),PhoneFilterLabel(false),false);
            Row(I18n.T("مالك الجهاز"),s.Owner?I18n.T("سِتر"):I18n.T("غير مؤكّد"),s.Owner,!s.Installed);
            Row(I18n.T("رمز الحماية"),!got?I18n.T("غير مؤكّد"):s.Pin=="ready"?I18n.T("جاهز"):s.Pin=="legacy"?I18n.T("يحتاج تحديثًا"):
                s.Pin=="none"?I18n.T("بانتظار إنشائه"):I18n.T("تعذّر التحقّق"),got && s.Pin=="ready",!got || s.Pin=="none");
            Row(I18n.T("الفلتر العائلي"),!got?I18n.T("غير مؤكّد"):preparing?I18n.T("جارٍ التحقّق"):
                s.Policy=="legacy"?I18n.T("إعدادات إصدار سابق"):s.Policy=="oldvpn"?I18n.T("اتصال سِتر الدائم السابق"):
                s.Policy=="repair"?I18n.T("بحاجة لإعادة البناء"):
                s.Policy=="inherited"?I18n.T("قيد من المدير السابق"):s.Policy=="partial"?I18n.T("قيود غير مكتملة"):
                externalVpn?I18n.T("اتصال VPN خارجي"):locked?(s.Route=="dns"?I18n.T("الإعداد مقفل"):I18n.T("مقفل دون اتصال مؤكّد")):I18n.T("بانتظار التفعيل"),
                verified,!got || preparing || (s.Policy=="off" && !externalVpn),
                I18n.T("يقفل سِتر إعدادات الفلتر على الهاتف. راجع نتيجة فحص المواقع للتأكّد من عمل الحجب على شبكتك."));
            int detailEnd=summary.Children.Count;
            Row(I18n.T("فلترة المواقع"),!got?I18n.T("غير مؤكّد"):s.Probe=="bypass"?I18n.T("رُصد تجاوز"):s.Probe=="fail"?I18n.T("فشل الاختبار"):
                s.Probe=="testing"?I18n.T("جارٍ الفحص"):verified?I18n.T("نجح على الشبكة الحالية"):I18n.T("لا نتيجة مؤكّدة"),
                verified,!got || s.Probe=="testing" || s.Probe=="unknown");
            if(got && (s.Words!=null || verified))Row(I18n.T("فلتر الكلمات"),s.Words=="off"?I18n.T("غير مفعّل"):
                s.Words=="partial"?I18n.T("بعض المتصفّحات فقط"):s.Words=="current"?I18n.T("القواعد محفوظة"):s.Words=="update"?I18n.T("حدّث القواعد برمزك"):
                s.Words=="missing"?I18n.T("راجع القواعد على الهاتف"):s.Words=="conflict"?I18n.T("سياسة حجب أخرى"):I18n.T("تعذّر الفحص"),
                s.Words=="current",s.Words=="off" || s.Words=="unknown" || s.Words==null,
                I18n.T("ميزة اختيارية. افتح «فلتر كلمات البحث» في سِتر على الهاتف لتفعيلها برمزك أو مراجعة المتصفّحات. حفظ القواعد في أندرويد لا يضمن تطبيقها في كل متصفّح."));
            bool automatic=usbFinish==UsbFinish.Waiting && !ended;
            Row(WirelessActive?I18n.T("التصحيح اللاسلكي"):I18n.T("تصحيح USB"),
                confirmed?I18n.T("تم إيقافه"):checking?I18n.T("جارٍ التحقّق والإيقاف"):off?I18n.T("بتأكيدك على الهاتف"):
                verifyUsb?I18n.T("تحقّق على الهاتف"):automatic?I18n.T("إيقاف تلقائي بعد النجاح"):I18n.T("إيقاف يدوي عند الانتهاء"),
                confirmed,!confirmed && !verifyUsb);
            ArrangeSummary(shell.ActualHeight>0?shell.ActualHeight:Height-39);
            // On a verified phone, show the site test, browser coverage and debugging state
            // up front. Keep ownership, PIN and package details accessible for troubleshooting.
            phoneDetailRows.Children.Clear();
            bool compactResult=verified && !s.FilterUpdatePending && requestedPolicy==null && !openingRebuild;
            phoneDetails.Visibility=compactResult?Visibility.Visible:Visibility.Collapsed;
            if(compactResult) {
                for(int i=1;i<detailEnd;i++) {
                    var row=summary.Children[1];
                    summary.Children.RemoveAt(1);
                    phoneDetailRows.Children.Add(row);
                }
            }
            string guide;
            if(checking) guide=I18n.T("أبقِ الكابل موصولًا حتى نتحقّق من الحماية ونوقف تصحيح USB.");
            else if(confirmed) guide=I18n.T("أكّد أندرويد إيقاف تصحيح USB. افصل الكابل الآن.");
            else if(verifyUsb) guide=I18n.T("تعذّر تأكيد الإيقاف. تأكّد من إيقاف تصحيح USB في خيارات المطوّر قبل فصل الكابل.");
            else if(openingRebuild) guide=I18n.T("نتحقّق من الهاتف ونسخة سِتر…");
            else if(displayInitial) guide=I18n.T("نراجع حالة سِتر على الهاتف…");
            else if(ended) guide=I18n.T("ابدأ جلسة جديدة لمراجعة حالة الهاتف.");
            else if(missing) guide=(previousPass?I18n.T("نجح آخر فحص قبل انقطاع الاتصال. "):"")+I18n.T("الحالة الآن غير مؤكّدة. انقطاع الاتصال لا يثبت إيقاف التصحيح.");
            else if(!s.Installed || !s.Owner) guide=I18n.T("تعذّر تأكيد نسخة سِتر وملكية الجهاز. أعد فحص الهاتف.");
            else if(!got) guide=reconnect?I18n.T("ابدأ جلسة جديدة للفحص والموافقة مجددًا."):I18n.T("ننتظر نتيجة مؤكّدة من سِتر.");
            else if(preparing) guide=I18n.T("أكمل التأكيد على الهاتف إن طُلب، ثم انتظر النتيجة.");
            else if(requestedPolicy!=null && showRebuild) guide=rebuildOpened?
                I18n.T("أكّد برمز الورقة على الهاتف، ثم انتظر فحص التصفّح والحجب."):
                I18n.T("تعذّر تأكيد فتح الخطوة. افتح سِتر على الهاتف واختر «إعادة بناء الحماية».");
            else if(verified && automatic) guide=!s.ReadyToFinish?I18n.T("افتح «فلتر كلمات البحث» في سِتر على الهاتف وراجع حالته."):I18n.T("نستعد لإيقاف تصحيح USB.");
            else if(verified) guide=manualStage && settingsFallback?
                I18n.T("افتح الضبط وابحث عن «خيارات المطوّر». ")+DisconnectTip:DisconnectTip;
            else if(s.Pin=="none") guide=I18n.T("اختر «تفعيل الحماية معًا» على الهاتف وراجع الأذونات.")+
                "\n"+I18n.T("اكتب الرمز على ورقة أولًا، ثم أكّد حفظه في مكان آمن.");
            else if(s.Pin=="unknown") guide=I18n.T("تعذّر التحقّق من رمز الحماية. راجع سِتر على الهاتف. لن يطلب الكمبيوتر الرمز.");
            else if(needsRepair) guide=s.Pin=="legacy"?
                I18n.T("اضغط «إعادة بناء الحماية». اكتب الرمز الجديد على ورقة، ثم أدخل الرمز السابق والجديد على الهاتف."):
                I18n.T("اضغط «إعادة بناء الحماية» لضبط الفلتر العائلي ثم أكّد برمز الورقة على الهاتف. تبقى بياناتك محفوظة.");
            else if(s.Pin=="legacy") guide=I18n.T("اختر «تغيير رمز الحماية» في سِتر. اكتب الرمز الجديد على ورقة، ثم أدخل الرمز السابق والجديد على الهاتف.");
            else if(s.Policy=="inherited") guide=I18n.T("افتح «مراجعة إدارة الجهاز» في سِتر وأكّد رفع قيد المدير السابق برمزك.");
            else if(externalVpn) guide=I18n.T("قد يتجاوز VPN الخارجي الحجب. افصله ثم أعد الفحص من سِتر على شبكتك العادية.");
            else if(s.Probe=="bypass" || s.Probe=="fail") guide=I18n.T("راجع سبب الخلل في سِتر. لا تعتمد على الحجب حتى ينجح الفحص.");
            else if(!locked) guide=I18n.T("اختر «تفعيل الحماية معًا» على الهاتف وراجع الأذونات.");
            else if(s.Route!="dns") guide=I18n.T("لم يتأكّد اتصال الفلتر. تحقّق من الإنترنت وأعد الفحص. إن تعذّر التصفّح، اختر «مراجعة إدارة الجهاز» ثم «رفع قيود سِتر بالرمز».");
            else guide=s.Probe=="testing"?I18n.T("يفحص سِتر الشبكة. انتظر النتيجة."):I18n.T("افتح سِتر واضغط «فحص الحماية» على الشبكة الحالية.");
            if(off) guide=I18n.T("سجّلنا تأكيدك لهذه الجلسة فقط. راجع حالة الحجب في سِتر بعد فصل الاتصال.");
            // Preserve USB instructions on manual and wireless sessions. The update
            // is performed on the phone under its own PIN, never via this reading.
            if(s.WordUpdatePending && !checking && !UsbEnded) {
                string update=I18n.T("حدّث فلتر الكلمات برمزك على الهاتف.");
                guide=verified && automatic && !off ? update : guide+"\n"+update;
            }
            if(verified && !checking && s.Words=="off")
                guide+="\n"+I18n.T("فلتر الكلمات غير مفعّل");
            if(verified && !checking && s.Words=="partial")
                guide+="\n"+I18n.T("فلتر الكلمات")+" · "+I18n.T("بعض المتصفّحات فقط");
            if(nextInstruction.Text!=guide) {
                bool caution=s.WordUpdatePending || (verified && !s.ReadyToFinish) || (!off && (verifyUsb || missing || ended || needsRepair || externalVpn ||
                    s.Probe=="bypass" || s.Probe=="fail" || (verified && automatic && !s.ReadyToFinish)));
                followNote.Background=BrushOf(caution?"#FFF4E1":Soft);
                followIcon.Content=Glyph(caution?"warning":confirmed?"check":checking?"plug":"info",caution?"#94510E":Green,21);
                nextInstruction.Foreground=BrushOf(caution?"#734312":"#145747");
                nextInstruction.Text=guide;
                if(UsbEnded || checking)scroll.ScrollToTop();
            }
            header.Text=checking?I18n.T("نُنهي إعداد الهاتف"):
                verifyUsb && !off?I18n.T("تحقّق من تصحيح USB"):openingRebuild?I18n.T("نفتح التأكيد على الهاتف"):
                verified?s.CoverageTitle(confirmed):
                ended?I18n.T("انتهت جلسة المتابعة"):preparing?I18n.T("جارٍ التحقّق على الهاتف"):
                missing?I18n.T("توقّفت المتابعة المباشرة"):needsRepair?I18n.T("راجع إعدادات الحماية"):I18n.T("أكمل الإعداد على الهاتف");
            footer.Text=confirmed || checking?"":off?I18n.T("حالة التصحيح بتأكيدك، دون تحقّق آلي."):
                verifyUsb?I18n.T("انقطاع الاتصال وحده لا يؤكّد إيقاف التصحيح."):
                (needsRepair || preparing || openingRebuild || requestedPolicy!=null)?I18n.T("اكتب الرمز على الهاتف فقط."):
                automatic && !missing?I18n.T("سيحاول سِتر إيقاف تصحيح USB بعد اكتمال الإعداد."):
                verified && !missing?"":DisconnectTip;
            footer.Visibility=footer.Text.Length==0?Visibility.Collapsed:Visibility.Visible;
            manual.Visibility=(missing || off || verifyUsb)?Visibility.Visible:Visibility.Collapsed;
            rebuild.Visibility=showRebuild?Visibility.Visible:Visibility.Collapsed;
            rebuild.IsEnabled=showRebuild && !readingStatus;
            PrimaryAction(rebuild,!verified);
            newSession.Visibility=reconnect?Visibility.Visible:Visibility.Collapsed;
            PrimaryAction(finish,!reconnect && (verified || !showRebuild));
            finish.IsEnabled=!checking;
            deviceButton.IsEnabled=!checking;
            openDeveloper.Visibility=(!checking && !UsbEnded && !off && s.Connected)?Visibility.Visible:Visibility.Collapsed;
            openDeveloper.IsEnabled=!readingStatus && s.Connected;
        }
    }
}
