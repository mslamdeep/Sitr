using System;
using System.Collections.Generic;
using System.Linq;
using System.Threading.Tasks;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Automation;
using Microsoft.Win32;

[assembly: System.Reflection.AssemblyTitle("مساعد حماية سِتر")]
[assembly: System.Reflection.AssemblyProduct("Sitr")]
[assembly: System.Reflection.AssemblyVersion("1.20.0.0")]
[assembly: System.Runtime.Versioning.TargetFramework(".NETFramework,Version=v4.8")]

namespace Sitr.Activation
{
    internal static class Program
    {
        [System.Runtime.InteropServices.DllImport("user32.dll", CharSet=System.Runtime.InteropServices.CharSet.Unicode,
            ExactSpelling=true)]
        private static extern int MessageBoxW(IntPtr owner, string text, string caption, uint type);

        // This path must work even when WPF cannot initialize. No device data or
        // filesystem paths are included in the diagnostic shown to the user.
        [STAThread] public static void Main(string[] args) {
            try {
                Run(args);
            } catch(Exception ex) {
                Environment.ExitCode=1;
                var cause=ex.GetBaseException();
                string id=cause.GetType().Name+" (0x"+cause.HResult.ToString("X8")+")";
                MessageBoxW(IntPtr.Zero,
                    "تعذّر تشغيل سِتر. تأكّد من تحديث ويندوز وتوفّر ‎.NET Framework 4.8‎ أو أحدث. أرسل رمز الخطأ للدعم إن تكرر.\n\n"+
                    "Sitr could not run. Check Windows Update and .NET Framework 4.8 or later. If this continues, report this code.\n\n"+
                    id,"Sitr "+typeof(Program).Assembly.GetName().Version.ToString(3),0x10);
            }
        }

        [System.Runtime.CompilerServices.MethodImpl(System.Runtime.CompilerServices.MethodImplOptions.NoInlining)]
        private static void Run(string[] args) {
            bool desktop=args.Length==1 && args[0]=="--pc";
            if(args.Length!=0 && !desktop) {
                Environment.ExitCode=PcController.Confirm(args);
                return;
            }
            bool created;
            using (var mutex = new System.Threading.Mutex(true, @"Local\SitrActivator.SingleInstance", out created)) {
                if (!created) {
                    MessageBox.Show(I18n.T("مساعد سِتر مفتوح بالفعل. ارجع إلى نافذته من شريط المهام."), I18n.T("سِتر"));
                    return;
                }
                var app = new Application { ShutdownMode = ShutdownMode.OnMainWindowClose };
                app.Run(new AssistantWindow(desktop));
            }
        }
    }

    internal sealed partial class AssistantWindow
    {
        private bool working;
        private string toolsPath;
        private IBridge bridge;
        private const string Download = "https://developer.android.com/tools/releases/platform-tools";
        private const string Drivers = "https://developer.android.com/studio/run/oem-usb";

        internal const string PublicSite="https://mslamdeep.github.io/Sitr/";
        // Only compare the version in the official site's download link. No device data,
        // downloaded executables or links supplied by the remote page are used.
        internal static Version PublishedAssistant(string html) {
            var links=System.Text.RegularExpressions.Regex.Matches(html,
                @"href=""https://github\.com/mslamdeep/Sitr/releases/download/windows-v([0-9]{1,5}\.[0-9]{1,5}\.[0-9]{1,5})/Sitr-Activator\.exe""");
            Version result;
            return links.Count==1 && Version.TryParse(links[0].Groups[1].Value,out result)?result:null;
        }
        internal static Version PublishedAndroid(string html) {
            // Read only the Android version attached to the one Windows download.
            if(String.IsNullOrEmpty(html) || PublishedAssistant(html)==null)return null;
            var matches=System.Text.RegularExpressions.Regex.Matches(html,
                @"\bdata-android=""([0-9]{1,5}\.[0-9]{1,5}\.[0-9]{1,5})""");
            Version value;
            return matches.Count==1 && Version.TryParse(matches[0].Groups[1].Value,out value)?value:null;
        }
        private static string FetchPublishedAssistant() {
            var request=(System.Net.HttpWebRequest)System.Net.WebRequest.Create(PublicSite);
            request.AllowAutoRedirect=false;
            request.UserAgent="Sitr-Release-Check";
            request.Timeout=request.ReadWriteTimeout=7000;
            request.CachePolicy=new System.Net.Cache.RequestCachePolicy(System.Net.Cache.RequestCacheLevel.NoCacheNoStore);
            using(var response=(System.Net.HttpWebResponse)request.GetResponse()) {
                const int limit=256*1024;
                if(response.StatusCode!=System.Net.HttpStatusCode.OK || response.ContentLength>limit)return null;
                using(var stream=response.GetResponseStream()) {
                    var bytes=new byte[limit+1];
                    int used=0,n;
                    while((n=stream.Read(bytes,used,bytes.Length-used))>0) {
                        used+=n;
                        if(used>limit)return null;
                    }
                    return System.Text.Encoding.UTF8.GetString(bytes,0,used);
                }
            }
        }
        private async void CheckPublishedAssistant(Button button) {
            if(!button.IsEnabled || ending)return;
            button.IsEnabled=false;
            string page=null;
            try { page=await Task.Run(new Func<string>(FetchPublishedAssistant)); }
            catch(Exception) { /* Offline or unavailable. Do not infer that this copy is current. */ }
            finally { button.IsEnabled=true; }
            if(ending || !button.IsVisible || !IsActive)return;
            var local=new Version(typeof(AssistantWindow).Assembly.GetName().Version.ToString(3));
            Version published=String.IsNullOrEmpty(page)?null:PublishedAssistant(page);
            Version phone=published==null?null:PublishedAndroid(page);
            bool update=published!=null && (published>local ||
                (phone!=null && published==local && phone>new Version(Activation.Version)));
            string title=update?I18n.T("يتوفّر تحديث"):I18n.T("التحقّق من التحديثات");
            string body=I18n.T("نسخة المساعد")+"  "+local+"    ·    Android "+Activation.Version+"\n"+
                (published==null?I18n.T("تعذّر التحقّق من الإصدار المنشور."):
                    I18n.T("الإصدار المنشور")+"  "+published+(phone==null?"":"    ·    Android "+phone));
            if(published!=null && !update) {
                MessageBox.Show(this,body,title,MessageBoxButton.OK,MessageBoxImage.Information);
                return;
            }
            if(MessageBox.Show(this,body+"\n\n"+I18n.T("فتح موقع سِتر")+"?",title,MessageBoxButton.YesNo,
                MessageBoxImage.Question,MessageBoxResult.No)==MessageBoxResult.Yes)Browse(PublicSite);
        }

        private void Intro() {
            ResumeTools=null;
            StopFollowUp();
            if(ReleaseWifi(Intro))return;
            autoSelect=false;
            Page(0,I18n.T("جهّز هاتف أندرويد"),null);
            var notice=Tip(I18n.T("سِتر ")+Activation.Version+I18n.T(" جاهز للتثبيت أو التحديث."),false,"shield");
            ConnectionOptions(false);
            int guideStart=main.Children.Count;
            Line(StartHint(),17,Muted,false,8);
            SetupStep(I18n.T("١"),I18n.T("اضغط «رقم الإصدار» ٧ مرات"),I18n.T("مكانه في «حول الهاتف»"),"code",SetupPage.About,Intro);
            SetupStep(I18n.T("٢"),I18n.T("فعّل تصحيح USB"),I18n.T("مكانه في «خيارات المطوّر»"),"toggle",SetupPage.Usb,Intro);
            Step(I18n.T("٣"),I18n.T("وصّل كابل البيانات"),I18n.T("افتح قفل الهاتف واضغط «سماح»."),"plug",
                I18n.T("استخدم كابلًا يدعم نقل الملفات. إذا لم يظهر طلب السماح، افتح إشعار USB واختر «نقل الملفات» ثم أعد التوصيل."));
            // Include the separators and settings shortcuts in the same visibility change.
            var instructions=main.Children.Cast<UIElement>().Skip(guideStart).ToArray();
            var matched=Line("",18,Ink,true,14);
            matched.Visibility=Visibility.Collapsed;
            AutomationProperties.SetLiveSetting(notice,AutomationLiveSetting.Polite);
            WatchConnectedVersion(notice,phone=>{
                foreach(var item in instructions)item.Visibility=phone==null?Visibility.Visible:Visibility.Collapsed;
                matched.Visibility=phone==null?Visibility.Collapsed:Visibility.Visible;
                if(phone!=null)matched.Text=phone.Package==PackageState.NotChecked
                    ? I18n.T("انتقل إلى المستخدم الرئيسي ثم أعد الفحص.")
                    : I18n.T("طابق الطراز وآخر ٤ خانات من الرقم التسلسلي.");
                header.Text=phone==null?I18n.T("جهّز هاتف أندرويد"):DesktopText.PhoneConnected;
            });
            ActionButton(I18n.T("مساعدة"),Help,false);
        }
        private void Help() {
            Page(0,I18n.T("مساعدة الاتصال"),null);
            SetupStep(I18n.T("١"),I18n.T("خيارات المطوّر غير ظاهرة؟"),I18n.T("إظهارها من «حول الهاتف»"),"code",SetupPage.About,Help);
            Step(I18n.T("٢"),I18n.T("الهاتف يشحن فقط؟"),I18n.T("اختر «نقل الملفات» من إشعار USB."),"plug",I18n.T("إذا لم يظهر الخيار، جرّب كابل بيانات أو منفذ USB آخر."));
            Step(I18n.T("٣"),I18n.T("لم يظهر طلب السماح؟"),I18n.T("افتح القفل وأعد توصيل الكابل."),"phone",I18n.T("تأكّد من تفعيل تصحيح أخطاء USB. اترك خيار «فتح قفل OEM» دون تغيير."));
            Tip(I18n.T("في سامسونج، راجع تنبيه «الحظر التلقائي» إن ظهر. لا تعطّل الحماية تلقائيًا."),false);
            Link(I18n.T("تعريفات USB من الشركات المصنّعة"),delegate { Browse(Drivers); });
            Link(I18n.T("نقل الإدارة من Andoff"),delegate { TransferHelp(false); });
            Link(I18n.T("تسجيل جهاز جديد برمز QR"),()=>QrHelp(Help));
            footer.Text=I18n.T("إذا كان الجهاز تابعًا للعمل، راجع المسؤول. لا تحذف حساباتك أو المجلد الآمن.");
            ActionButton(I18n.T("فحص الاتصال"),Detect,true); ActionButton(I18n.T("البداية"),Intro,false);
        }
        private void QrHelp(Action back) {
            Page(0,I18n.T("تسجيل جهاز جديد برمز QR"),I18n.T("للأجهزة المؤهّلة في شاشة الترحيب الأولى، دون تصحيح USB."));
            Tip(I18n.T("لا تُعد ضبط هاتفك الحالي. قد يطلب أندرويد مسح الجهاز الجديد إذا فشل التسجيل."),true);
            Step(I18n.T("١"),I18n.T("جهّز رابط التطبيق"),I18n.T("رابط HTTPS مباشر لملف سِتر الموقّع."),"download",I18n.T("يجب أن تطابق نسخة APK النسخة المثبّتة على الهاتف الآخر."));
            Step(I18n.T("٢"),I18n.T("أنشئ الرمز على الهاتف الآخر"),I18n.T("في سِتر افتح «إدارة الجهاز» ثم «إعداد رمز QR لجهاز جديد»."),"qr",I18n.T("أدخل الرابط وانتظر تأكيد مطابقة ملف التطبيق قبل عرض الرمز."));
            Step(I18n.T("٣"),I18n.T("امسح الرمز بالجهاز الجديد"),I18n.T("اضغط ٦ مرات في موضع واحد على شاشة الترحيب."),"phone",I18n.T("اتصل بالواي فاي إذا طُلب. قد يرفض الجهاز مديرًا غير معتمد. تحقّق من الملكية داخل سِتر بعد التسجيل."));
            footer.Text=I18n.T("راجع اسم سِتر وصلاحياته قبل الموافقة.");
            ActionButton(I18n.T("رجوع"),back,true);
        }
        // Open the published notice only when the user requests it.
        private void PrivacyLink() {
            string label=I18n.T("الخصوصية وحدود الحماية");
            if(I18n.Tag!="ar" && I18n.Tag!="en")label+=" (EN)";
            string url="https://mslamdeep.github.io/Sitr/policies.html#privacy"+(I18n.Tag=="ar"?"-ar":"");
            Link(label,()=>Browse(url));
        }
        private void Tools(string error) {
            Page(1,I18n.T("جهّز أداة الاتصال"),I18n.T("تحتاج إلى أدوات Google مرة واحدة على هذا الكمبيوتر."));
            if (!String.IsNullOrEmpty(error)) Tip(error,true);
            Step(I18n.T("١"),I18n.T("نزّل أدوات ويندوز"),DesktopText.ToolsInfo,"download");
            Link(DesktopText.Terms,()=>Browse("https://developer.android.com/studio/terms"));
            PrivacyLink();
            Step(I18n.T("٢"),DesktopText.Manual,I18n.T("اختر ملف ZIP كما هو أو حدّد adb.exe."),"file");
            Link(I18n.T("إعادة البحث على الكمبيوتر"),ContinueTools);
            Link(I18n.T("فتح موقع Google"),()=>Browse(Download));
            ActionButton(DesktopText.Accept,GetTools,true);
            ActionButton(I18n.T("اختيار الملف"),PickTools,false); ActionButton(I18n.T("رجوع"),Intro,false);
        }
        private void GetTools() {
            Run(1,I18n.T("جارٍ التحقق من أدوات Google"),GoogleTools.DownloadOfficial,
                path=>{toolsPath=path;ContinueTools();},message=>Tools(DesktopText.DownloadError));
        }
        private void PickTools() {
            var picker=new OpenFileDialog {Title=I18n.T("اختر أدوات أندرويد من Google"),Filter="Android Platform Tools|*.zip;adb.exe",Multiselect=false,CheckFileExists=true};
            if(picker.ShowDialog(this)!=true)return;
            string selected=picker.FileName;
            Run(1,I18n.T("جارٍ التحقق من أدوات Google"),()=>GoogleTools.Select(selected),path=>{ toolsPath=path; ContinueTools(); },Tools);
        }
        private void ContinueTools() {
            Action next=ResumeTools;
            ResumeTools=null;
            if(next!=null) next(); else Detect();
        }
        private void Detect() {
            StopFollowUp();
            if(ReleaseWifi(Detect))return;
            string file=toolsPath;
            Run(1,I18n.T("نبحث عن أداة الاتصال"),()=>file!=null && GoogleTools.Trusted(file)?file:GoogleTools.Find(),path=>{
                if (path == null) { Tools(null);return; }
                toolsPath=path;bridge=new Bridge(path); ReadDevices();
            },Tools);
        }
        private void RefreshDevices() {
            autoSelect=false;
            if(ReleaseWifi(WirelessPage))return;
            ReadDevices();
        }
        private void ReadDevices() {
            var api=bridge;
            Run(1,I18n.T("نبحث عن الأجهزة المتصلة"),()=>api.Devices(),Recognize,ConnectionFailure);
        }
        private void ConnectionFailure(string message) {
            Page(1,I18n.T("تعذّر فحص الاتصال"),message);
            Line(WirelessActive?I18n.T("راجع التصحيح اللاسلكي واتصال الهاتف والكمبيوتر بالشبكة نفسها. إذا انقطع الإقران فاختر «نسيان» على الهاتف ثم أعد الإقران."):
                I18n.T("افتح قفل الهاتف وتحقّق من إذن التصحيح."),17,Ink,false,16);
            ActionButton(I18n.T("إعادة الفحص"),RetryLink,true);
            if(WirelessActive) ActionButton(I18n.T("إعادة الإقران"),WirelessPage,false);
            else ActionButton(I18n.T("اختيار الأدوات"),PickTools,false);
            ActionButton(I18n.T("البداية"),Intro,false);
        }
        private void ShowDevices(List<Target> devices) {
            if (devices.Count == 0) {
                Page(1,I18n.T("بانتظار توصيل الهاتف"),I18n.T("نراجع الاتصال تلقائيًا كل ٣ ثوانٍ."));
                Step(I18n.T("١"),I18n.T("وصّل كابل بيانات"),I18n.T("افتح القفل واختر «نقل الملفات» إذا ظهر الخيار."),"plug");
                SetupStep(I18n.T("٢"),I18n.T("فعّل تصحيح USB واضغط «سماح»"),I18n.T("مكانه في «خيارات المطوّر»"),"toggle",SetupPage.Usb,Detect);
                footer.Text=I18n.T("إن لم يظهر الهاتف، راجع الكابل والإذن أو اختر الاتصال اللاسلكي.");
                Link(I18n.T("الاتصال لاسلكيًا"),WirelessPage);
                ActionButton(I18n.T("إعادة الفحص"),Detect,true); ActionButton(I18n.T("مساعدة"),Help,false); ActionButton(I18n.T("البداية"),Intro,false);
                return;
            }
            if (devices.Count==1 && WaitingForUsbPermission(devices[0])) {
                Page(1,I18n.T("تابع على هاتفك"),devices[0].Label);
                Tip(I18n.T("على الهاتف  ←  السماح بتصحيح USB  ←  سماح. ننتظر موافقتك."),false,"phone");
                Line(I18n.T("نراجع الاتصال تلقائيًا كل ٣ ثوانٍ."),17,Muted,false,12);
                footer.Text=I18n.T("التصحيح يمنح صلاحيات واسعة. اسمح لحاسوب تثق به فقط.");
                ActionButton(I18n.T("إعادة الفحص"),RefreshDevices,false);
                ActionButton(I18n.T("مساعدة"),Help,false);
                ActionButton(I18n.T("البداية"),Intro,false);
                return;
            }
            Page(1,I18n.T("اختر جهازك"),I18n.T("نفحص النظام والإدارة وعدد الحسابات والمستخدمين دون عرض أسماء الحسابات."));
            foreach (Target item in devices.OrderBy(d=>d.Virtual)) {
                Target t = item;
                var box=PanelBox(White,14);
                box.BorderBrush=BrushOf(BorderColor);box.BorderThickness=new Thickness(1);
                box.Padding=new Thickness(15,12,15,12);box.Margin=new Thickness(0,13,0,0);
                var row=Columns(52);
                row.ColumnDefinitions.Add(new ColumnDefinition { Width=GridLength.Auto });
                var icon=PanelBox(t.Ready?Soft:"#FFF4E1",12);icon.Width=icon.Height=42;
                icon.Child=Glyph(t.Virtual?"screen":"phone",t.Ready?Green:"#8B4D20",23);
                At(row,icon,0);
                var info=new StackPanel { VerticalAlignment=VerticalAlignment.Center, Margin=new Thickness(8,0,10,0) };
                info.Children.Add(Txt((t.Virtual?I18n.T("محاكي اختبار    "):I18n.T("هاتف    ")) + t.Label,18,Ink,true));
                string msg;
                if (t.Ambiguous) msg=I18n.T("هناك جهاز آخر بالاسم والنهاية نفسيهما. افصل الأجهزة الأخرى ثم أعد الفحص.");
                else if (t.Ready) msg = t.Virtual ? I18n.T("فحص المحاكي فقط.") : I18n.T("طابق الطراز وآخر ٤ خانات من الرقم التسلسلي.");
                else if(t.State=="unauthorized"||t.State=="authorizing")
                    msg=I18n.T("على الهاتف  ←  السماح بتصحيح USB  ←  سماح. ننتظر موافقتك.");
                else if(t.State=="device") msg=I18n.T("حدّث أدوات Google ثم أعد الفحص.");
                else msg=I18n.T("افتح قفل الهاتف وأعد توصيل الكابل.");
                info.Children.Add(Txt(msg,16,t.Ready?Muted:"#8B4D20",false));
                At(row,info,1);
                if (t.Ready) {
                    var b=Btn(t.Virtual?I18n.T("فحص المحاكي"):I18n.T("فحص هذا الهاتف"),()=>Scan(t),t.Virtual?1:0);
                    AutomationProperties.SetName(b,(t.Virtual?I18n.T("فحص المحاكي "):I18n.T("فحص الهاتف "))+t.Label);
                    b.VerticalAlignment=VerticalAlignment.Center;b.Margin=new Thickness(0);
                    At(row,b,2);
                }
                box.Child=row;main.Children.Add(box);
            }
            if(devices.Any(d=>!d.Ambiguous && !d.Ready && d.State=="device")) Link(I18n.T("تحديث أدوات Google"),delegate { Tools(null); });
            if(devices.Count>1) footer.Text=I18n.T("إذا التبس عليك الجهاز، افصل بقية الهواتف وأعد الفحص.");
            ActionButton(I18n.T("إعادة الفحص"),RefreshDevices,false);ActionButton(I18n.T("مساعدة"),Help,false); ActionButton(I18n.T("البداية"),Intro,false);
        }

        private void Scan(Target selected) {
            autoSelect=false;
            var engine=new Activation(bridge);
            Run(1,I18n.T("نفحص جاهزية الجهاز"),()=>{
                Inspection result=engine.Scan(selected);
                engine.SignalGuide(result);
                return result;
            },Review,ConnectionFailure);
        }
        private string Identity(Inspection f) {
            return (f.Device.Virtual?I18n.T("محاكي اختبار"):WirelessActive && !String.IsNullOrEmpty(f.Device.WifiName)?
                f.Device.WifiName:I18n.T("الهاتف المحدّد"))+"   •   "+f.Device.Label+I18n.T("   •   أندرويد ")+f.Release;
        }
        private static string Manager(OwnerKind owner) {
            switch(owner) {
                case OwnerKind.None:return I18n.T("لا يوجد");
                case OwnerKind.Sitr:return I18n.T("سِتر");
                case OwnerKind.Andoff:return "Andoff";
                case OwnerKind.Other:return I18n.T("إدارة أخرى أو ملف عمل");
                default:return I18n.T("تعذّر التحقق");
            }
        }
        internal static string PhoneFilterLabel(bool bundled) {
            return I18n.T("فلتر الكلمات")+" · "+(bundled ? I18n.T("يتوفّر تحديث")+" · "+Activation.Version :
                I18n.T("يحتاج تحديثًا")+" · "+I18n.T("نسخة المساعد")+" (Sitr ≥ "+FilterRelease.PhoneVersion+")");
        }
        internal static string PackageLabel(Inspection phone, bool blocked) {
            // The filter notice already includes the offered APK version.
            string label=phone.FilterUpdateBundled?I18n.T("المثبّت ")+phone.InstalledVersion:AppLabel(phone,blocked);
            return phone.FilterUpdatePending ? label+"   •   "+PhoneFilterLabel(phone.FilterUpdateBundled) : label;
        }
        private static string AppLabel(Inspection phone, bool blocked) {
            switch(phone.Package) {
                case PackageState.NotChecked:return I18n.T("لم تُفحص");
                case PackageState.Current:return (phone.FilterUpdatePending?I18n.T("المثبّت "):I18n.T("يطابق نسخة المساعد · "))+(phone.InstalledVersion ?? Activation.Version);
                case PackageState.Older:return I18n.T("المثبّت ")+phone.InstalledVersion+I18n.T(" · متاح ")+Activation.Version;
                case PackageState.Newer:return I18n.T("الهاتف أحدث من المساعد");
                case PackageState.Missing:return blocked?I18n.T("غير مثبّت"):I18n.T("جاهز للتثبيت · ")+Activation.Version;
                default:return I18n.T("نسخة غير مطابقة أو يتعذّر فحصها");
            }
        }

        private void Review(Inspection f) {
            Remember(f.Route==Plan.Blocked?2:3);
            bool blocked = f.Route == Plan.Blocked, transfer = f.Route == Plan.Transfer, assign = f.Route == Plan.Assign;
            bool updating=f.Package==PackageState.Older;
            Page(blocked?1:2, blocked?I18n.T("تعذّر التفعيل"):assign?I18n.T("راجع طلب الإدارة"):transfer?I18n.T("راجع نقل الإدارة"):
                updating?I18n.T("يتوفر تحديث لسِتر"):f.FilterUpdatePending?I18n.T("القواعد بحاجة إلى تحديث"):I18n.T("سِتر محدّث"),null);
            if(f.FilterUpdatePending) Tip(PhoneFilterLabel(f.FilterUpdateBundled),true);
            if(!blocked) {
                string notice=assign?I18n.T("ستمنح سِتر إدارة الجهاز بالكامل. بعد تأكيدك على الهاتف يضبط الفلتر العائلي ويقفل إعداداته ويمنع حذف سِتر حتى ترفع القيود برمزك."):
                    transfer?I18n.T("سيفحص سِتر هوية Andoff. يبدأ النقل من Andoff وقد تنتقل القيود. لا تضغط Revoke."):
                    f.NeedsInstall?I18n.T("يبقى سِتر مدير الجهاز. افحص الحماية بعد التحديث."):
                    I18n.T("افحص التصفّح والحجب على الهاتف.");
                if(!f.CheckVpn && !transfer) notice+=I18n.T(" قد يتجاوز VPN خارجي الحجب.");
                if(f.Advisories.Count>0) notice=String.Join("\n",f.Advisories)+"\n"+notice;
                Tip(notice,assign || transfer || f.Advisories.Count>0);
                PrivacyLink();
            }
            if(f.CheckVpn) Link(I18n.T("مراجعة VPN على الهاتف"),()=>InspectPanel(f,PhonePanel.Vpn));
            BeginSummary(f);
            if(!f.EligibleUser) {
                Row(I18n.T("تطبيق سِتر"),I18n.T("لم تُفحص النسخة بعد"),false,true);
                ArrangeSummary(shell.ActualHeight>0?shell.ActualHeight:Height-39);
                Tip(String.Join("\n",f.Problems),true);
                ActionButton(I18n.T("إعادة الفحص"),()=>Scan(f.Device),true);
                ActionButton(I18n.T("اختيار جهاز آخر"),RefreshDevices,false);
                return;
            }
            Row(I18n.T("إدارة الجهاز"),f.Admin?I18n.T("متاحة"):I18n.T("غير مؤكّدة"),f.Admin,hint:I18n.T("نفحص دعم الهاتف لإدارة الجهاز، ثم نتحقّق من المالك الحالي."));
            Row(I18n.T("المدير الحالي"),Manager(f.Owner),f.Owner!=OwnerKind.Other&&f.Owner!=OwnerKind.Unknown);
            if(f.Owner==OwnerKind.None) {
                Row(I18n.T("الحسابات"),f.Accounts<0?I18n.T("غير مؤكّدة"):f.Accounts==0?I18n.T("لا توجد"):f.Accounts+I18n.T(" على الجهاز"),f.Accounts==0);
                Row(I18n.T("المستخدمون"),f.Users==1?I18n.T("الرئيسي فقط"):f.Users>1?I18n.T("ملفات إضافية"):I18n.T("غير مؤكّد"),f.Users==1);
            }
            Row(I18n.T("تطبيق سِتر"),AppLabel(f,blocked),f.Package==PackageState.Current && !f.FilterUpdatePending,f.NeedsInstall,
                I18n.T("الإصدار المتاح ")+(f.Package==PackageState.Current ? f.InstalledVersion ?? Activation.Version : Activation.Version)+I18n.T(". بعد التثبيت أو التحديث يمكنك اختيار الفحص الثلاثي وفلتر الكلمات برمزك على الهاتف."));
            ArrangeSummary(shell.ActualHeight>0?shell.ActualHeight:Height-39);
            WatchVersion(f);
            if (blocked) {
                if(f.Problems.Count>0) Tip(String.Join("\n",f.Problems),true);
                footer.Text=I18n.T("لم نغيّر هاتفك. لا تُعد ضبطه.");
                var next=BlockedAction(f);
                if(next==PhoneRecovery.UpdateAssistant)
                    ActionButton(I18n.T("فتح موقع سِتر"),()=>Browse(PublicSite),true);
                if(next==PhoneRecovery.Accounts)
                    ActionButton(I18n.T("عرض الحسابات"),()=>InspectPanel(f,PhonePanel.Accounts),true);
                if(next==PhoneRecovery.Users)
                    ActionButton(DesktopText.OpenUsers,()=>InspectPanel(f,PhonePanel.Users),true);
                ActionButton(I18n.T("إعادة الفحص"),()=>Scan(f.Device),next==PhoneRecovery.Rescan);
                if(f.CanOpenAccounts && next!=PhoneRecovery.Accounts)
                    Link(I18n.T("عرض الحسابات"),()=>InspectPanel(f,PhonePanel.Accounts));
                if(f.Users>1 && next!=PhoneRecovery.Users)
                    Link(I18n.T("مراجعة الملفات والمستخدمين"),()=>InspectPanel(f,PhonePanel.Users));
                ActionButton(I18n.T("البداية"),Intro,false);return;
            }
            string install = f.Package==PackageState.Missing?I18n.T("تثبيت سِتر"):f.Package==PackageState.Older?I18n.T("تحديث سِتر"):I18n.T("فتح سِتر");
            string packageAction=f.NeedsInstall ? install+" "+Activation.Version : install;
            string action = assign?(f.NeedsInstall?packageAction+I18n.T(" وتعيينه مالكًا للجهاز"):I18n.T("تعيين سِتر مالكًا للجهاز")):packageAction;
            string follow=transfer?"":I18n.T(" ومتابعة الإعداد لمدة ١٥ دقيقة دون إرسال الرمز");
            if(!transfer && !WirelessActive && !f.Device.Virtual)
                follow+=I18n.T(" وإيقاف تصحيح USB تلقائيًا بعد نجاح الإعداد");
            var agree=new CheckBox {
                Content=Txt(I18n.T("أنا مالك الهاتف أو مفوّض بإدارته. أوافق على ")+action+follow+".",16,Ink,true),
                Margin=new Thickness(0,14,0,0), Template=ConsentStyle(),Cursor=System.Windows.Input.Cursors.Hand,FocusVisualStyle=null,
                VerticalContentAlignment=VerticalAlignment.Center,
                HorizontalContentAlignment=HorizontalAlignment.Stretch, MinHeight=42 };
            AutomationProperties.SetName(agree,((TextBlock)agree.Content).Text);
            PlaceConsent(agree);
            var confirm=ActionButton(assign?I18n.T("تفعيل إدارة سِتر"):updating?packageAction:f.NeedsInstall?install+I18n.T(" وفتحه"):I18n.T("فتح سِتر"),delegate {
                if(agree.IsChecked==true) Activate(f);
            },true);
            confirm.IsEnabled=false;
            agree.Checked+=(s,e)=>confirm.IsEnabled=true;
            agree.Unchecked+=(s,e)=>confirm.IsEnabled=false;
            ActionButton(I18n.T("اختيار جهاز آخر"),RefreshDevices,false);
            if(assign && f.Advisories.Count==0) footer.Text=I18n.T("أكمل إعداد الحماية على الهاتف بعد الموافقة.");
        }
        private void Activate(Inspection report) {
            var closed=finishSession;
            Run(2, I18n.T("نتحقّق من الجهاز من جديد"),()=>{
                // The previous session's end must not invalidate a later approved session.
                closed.Wait();
                return new Activation(bridge).Execute(report, message=>
                    Dispatcher.Invoke(new Action(()=>header.Text=message)));
            }, result=>Finish(report,result), message=>{
                    Page(2,I18n.T("لم يكتمل التحقّق"),Identity(report));
                    Tip(message,true);
                    Line(I18n.T("قد يكون سِتر مثبّتًا. أعد الفحص ولا تحذف المدير أو بياناته."),17,Ink,false,17);
                    EndNotice();
                    if(!WirelessActive)Link(I18n.T("مساعدة الاتصال"),Help);
                    ActionButton(I18n.T("فحص الجهاز مجددًا"),RetryLink,true);ActionButton(I18n.T("البداية"),Intro,false);
                });
        }
        private void EndNotice() {
            Tip(DisconnectTip,false);
        }
        private void Finish(Inspection f,Outcome result) {
            if (result.Route==Plan.Transfer) { TransferHelp(true);return; }
            if (!result.Verified) { ConnectionFailure(I18n.T("لم يتم التحقق من المالك.")); return; }
            FollowUp(f);
        }
        private void TransferHelp(bool connected) {
            Page(connected?3:0,I18n.T("نقل الإدارة من Andoff"),connected?I18n.T("المدير الحالي وحده يستطيع بدء النقل."):I18n.T("إذا كان Andoff هو المالك ويدعم النقل، يكفي تثبيت سِتر دون تصحيح USB."));
            Step(I18n.T("١"),I18n.T("افتح سِتر"),I18n.T("ابدأ التفعيل، واحفظ الرمز على ورقة، ثم أكّد فتح Andoff."),"lock",I18n.T("بعد التحقّق من Andoff اختر «تأكيد الموافقة بالرمز وفتح Andoff»."));
            Step(I18n.T("٢"),I18n.T("راجع النقل في Andoff"),I18n.T("افتح Transfer ownership وألصق المكوّن في Component-Name."),"transfer",I18n.T("في الوضع المتقدّم اختر Protection Features ثم General ثم Transfer ownership."));
            Tip(I18n.T("توقّف إذا تعذّر التحقق من سِتر أو غاب خيار النقل. قد تنتقل القيود والرجوع غير مضمون. لا تضغط Revoke ولا تحذف Andoff."),true);
            Step(I18n.T("٣"),I18n.T("تأكّد من الملكية"),I18n.T("في سِتر اضغط «إعادة فحص الملكية» قبل التفعيل."),"shield",I18n.T("إذا انتقل قيد من المدير السابق، افتح «مراجعة إدارة الجهاز» في سِتر وأكّد رفع القيد برمزك."));
            footer.Text=connected?DisconnectTip:I18n.T("لتثبيت سِتر من الكمبيوتر، ارجع إلى البداية.");
            ActionButton(connected?I18n.T("إعادة الفحص"):I18n.T("رجوع"),connected?(Action)RetryLink:Help,true);
            if(connected)ActionButton(I18n.T("إنهاء"),Close,false);
            else ActionButton(I18n.T("البداية"),Intro,false);
        }

        // Execute long-running ADB work off the UI thread. Never present raw process output.
        private async void Run<T>(int page, string title, Func<T> work, Action<T> success, Action<string> failure) {
            if(working)return;
            working=true;
            Page(page,title,I18n.T("أبقِ هاتفك مفتوحًا وموصولًا وراجع أي طلب إذن."));
            main.Children.Add(new ProgressBar { IsIndeterminate=true, Height=7, Foreground=BrushOf(Green),
                Background=BrushOf(Soft),Margin=new Thickness(0,28,0,18) });
            T value;
            try {
                value=await Task.Run(work);
            } catch(Exception ex) {
                working=false;
                string msg=ex is InvalidOperationException && I18n.KnownMessage(ex.Message)
                    ? ex.Message : I18n.T("تعذّر إتمام الخطوة. تأكّد من الاتصال وأدوات Google ثم أعد الفحص.");
                failure(msg);return;
            }
            working=false;success(value);
        }
    }
}

