using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.IO;
using System.Globalization;
using System.Threading.Tasks;
using System.Windows;
using System.Windows.Automation;
using System.Windows.Controls;
using System.Windows.Input;
using System.Windows.Media;

namespace Sitr.Activation
{
    internal static class PcLabels {
        private static readonly Dictionary<string,string[]> Labels=new Dictionary<string,string[]> {
            {"ar",new[]{"إكمال الحماية","قواعد المتصفّحات محفوظة"}},
            {"en",new[]{"Finish setup","Browser rules saved"}},
            {"es",new[]{"Completar la protección","Reglas del navegador guardadas"}},
            {"fr",new[]{"Terminer la configuration","Règles des navigateurs enregistrées"}},
            {"pt-BR",new[]{"Concluir a proteção","Regras dos navegadores salvas"}},
            {"de",new[]{"Schutz einrichten","Browserregeln gespeichert"}},
            {"tr",new[]{"Korumayı tamamla","Tarayıcı kuralları kaydedildi"}},
            {"id",new[]{"Lengkapi perlindungan","Aturan browser tersimpan"}},
            {"hi",new[]{"सुरक्षा सेटअप पूरा करें","ब्राउज़र के नियम सेव हो गए हैं"}},
            {"ur",new[]{"تحفظ مکمل کریں","براؤزر کے اصول محفوظ ہیں"}},
            {"zh-Hans",new[]{"完成防护设置","浏览器规则已保存"}}
        };
        internal static string Complete {get{return Labels[I18n.Tag][0];}}
        internal static string Saved {get{return Labels[I18n.Tag][1];}}
        internal static string TripleIntro {get{
            return I18n.T("خدمة تبدأ مع ويندوز وترسل أسماء النطاقات مشفّرة إلى CleanBrowsing وCloudflare Family وAdGuard Family. قد تحجب إعلانات أيضًا.")+" "+DesktopText.ResolverFallback;
        }}
    }

    internal sealed partial class AssistantWindow {
        private bool pcPage;
        private Viewbox desktopArt;
        private Viewbox ComputerArt() {
            var image=(Canvas)System.Windows.Markup.XamlReader.Parse(@"
<Canvas xmlns='http://schemas.microsoft.com/winfx/2006/xaml/presentation'
        xmlns:x='http://schemas.microsoft.com/winfx/2006/xaml'
        Width='280' Height='226' FlowDirection='LeftToRight' IsHitTestVisible='False'>
  <Canvas.Resources>
    <LinearGradientBrush x:Key='metal' StartPoint='0,0' EndPoint='0.9,1'>
      <GradientStop Color='#BFF7DF' Offset='0'/><GradientStop Color='#55C9A8' Offset='0.34'/>
      <GradientStop Color='#1C8171' Offset='0.72'/><GradientStop Color='#8FE4C7' Offset='1'/>
    </LinearGradientBrush>
    <LinearGradientBrush x:Key='glass' StartPoint='0,0' EndPoint='0.9,1'>
      <GradientStop Color='#65DDB8' Offset='0'/><GradientStop Color='#108D7B' Offset='0.45'/>
      <GradientStop Color='#064442' Offset='1'/>
    </LinearGradientBrush>
  </Canvas.Resources>
  <Ellipse Width='250' Height='222' Canvas.Left='15' Canvas.Top='2'>
    <Ellipse.Fill><RadialGradientBrush><GradientStop Offset='0' Color='#9846D9A3'/><GradientStop Offset='1' Color='#0046D9A3'/></RadialGradientBrush></Ellipse.Fill>
  </Ellipse>
  <Ellipse Width='207' Height='207' Canvas.Left='35' Canvas.Top='9' Stroke='#422EF5BE' StrokeDashArray='2 5'/>
  <Ellipse Width='182' Height='182' Canvas.Left='48' Canvas.Top='21' Stroke='#372EF5BE'/>
  <Path Data='M24 91 C-12 122 10 168 145 130 S300 56 237 58' Stroke='#544CDBB8' StrokeThickness='1.25'/>
  <Path Fill='#FFDA99' Data='M52 11 Q53 23 65 24 Q53 25 52 37 Q51 25 39 24 Q51 23 52 11 M260 133 Q261 139 267 140 Q261 141 260 147 Q259 141 253 140 Q259 139 260 133'/>
  <Path Fill='#A5FAD8' Data='M224 13 Q225 22 234 23 Q225 24 224 33 Q223 24 214 23 Q223 22 224 13 M30 165 Q31 173 39 174 Q31 175 30 183 Q29 175 21 174 Q29 173 30 165'/>
  <Ellipse Width='6' Height='6' Canvas.Left='16' Canvas.Top='69' Fill='#87F4CE'/>
  <Ellipse Width='5' Height='5' Canvas.Left='245' Canvas.Top='47' Fill='#FFDE9F'/>
  <Ellipse Width='145' Height='13' Canvas.Left='62' Canvas.Top='194' Fill='#40041719'/>
  <Path Data='M110 151 H155 L162 191 H103Z' Fill='{StaticResource metal}' Stroke='#8BE5C7'/>
  <Path Data='M111 159 H155 L157 172 H109Z' Fill='#5010443B'/>
  <Path Data='M100 188 H164 L185 195 Q187 200 181 200 H83 Q77 200 79 195Z' Fill='{StaticResource metal}' Stroke='#52B99C'/>
  <Path Data='M80 195 H183' Stroke='#B9F4DE' StrokeThickness='1.5'/>
  <Rectangle Canvas.Left='31' Canvas.Top='44' Width='208' Height='123' RadiusX='11' RadiusY='11' Fill='#5705191B'/>
  <Rectangle Canvas.Left='28' Canvas.Top='40' Width='208' Height='122' RadiusX='10' RadiusY='10' Fill='{StaticResource metal}' Stroke='#94E9CD' StrokeThickness='1.3'/>
  <Path Data='M28 146 V50 Q28 40 38 40 H226 Q236 40 236 50 V146Z' Fill='#062E2E'/>
  <Rectangle Canvas.Left='34' Canvas.Top='46' Width='196' Height='94' RadiusX='5' RadiusY='5' Fill='{StaticResource glass}'/>
  <Path Data='M34 117 C90 104 86 46 147 46 H39 Q34 46 34 51Z' Fill='#237BFFDD'/>
  <Path Data='M34 126 C116 117 85 60 222 53 M34 134 C130 125 109 73 223 65 M63 140 C134 124 138 81 230 82' Stroke='#3D8AF6D6'/>
  <Ellipse Width='5' Height='5' Canvas.Left='129.5' Canvas.Top='151.5' Fill='#E6FFF6'/>
  <Rectangle Canvas.Left='49' Canvas.Top='61' Width='117' Height='65' RadiusX='6' RadiusY='6' Fill='#B60A4B43' Stroke='#84D4B8'/>
  <Path Data='M49 75 H166' Stroke='#73C9AF'/>
  <Ellipse Width='4' Height='4' Canvas.Left='56' Canvas.Top='66' Fill='#FFDA99'/>
  <Ellipse Width='4' Height='4' Canvas.Left='64' Canvas.Top='66' Fill='#ABF3D3'/>
  <Ellipse Width='4' Height='4' Canvas.Left='72' Canvas.Top='66' Fill='#65CEA9'/>
  <Path Data='M85 89 H133 M85 102 H117 M85 115 H126' Stroke='#92F3D2' StrokeThickness='3.5' StrokeStartLineCap='Round' StrokeEndLineCap='Round'/>
  <Path Data='M61 88 L64 91 70 85 M61 101 L64 104 70 98 M61 114 L64 117 70 111' Stroke='#A6F6D8' StrokeThickness='2.2' StrokeLineJoin='Round' StrokeStartLineCap='Round' StrokeEndLineCap='Round'/>
  <Canvas x:Name='Badge' Canvas.Left='133' Canvas.Top='59'>
    <Canvas.RenderTransform><RotateTransform Angle='8' CenterX='59' CenterY='59'/></Canvas.RenderTransform>
  </Canvas>
</Canvas>");
            AddDeviceShield(image);
            return new Viewbox { Child=image,Stretch=Stretch.Uniform,MaxWidth=314,MaxHeight=265,
                FlowDirection=FlowDirection.LeftToRight,VerticalAlignment=VerticalAlignment.Center };
        }

        private static string[] PcStages { get { return new string[] {I18n.T("فحص الحاسوب"),I18n.T("اختيار الحماية"),I18n.T("التحقّق من الحماية")}; } }
        private static readonly string[] PcIcons={"screen","consent","shield"};
        private int pcStage;
        private bool pcComplete;

        private void PcRail() {
            artwork.Visibility=Visibility.Collapsed;
            desktopArt.Visibility=Visibility.Visible;
            railProgress.Text=working?I18n.T("نعمل على هذا الحاسوب"):pcStage==1?I18n.T("بموافقة مسؤول ويندوز"):I18n.T("حماية الحاسوب");
            stepName.Text=I18n.T("الحاسوب   •   ")+Numbers[pcStage]+I18n.T(" من ٣   •   ")+PcStages[pcStage];
            AutomationProperties.SetName(stepName,stepName.Text);
            DrawProgress(PcStages,PcIcons,pcStage,pcComplete);
        }
        private void PcFrame(int step,string title,bool complete=false) {
            Page(0,title,null);
            pcPage=true;
            pcStage=step;
            pcComplete=complete;
            PcRail();
        }
        private TextBlock desktopFilterHint;
        private string desktopDefaultText;
        private int pickerCheck;
        private async void RefreshDesktopFilterHint() {
            int request=++pickerCheck;
            PcStatus status=null;
            try {status=await Task.Run(()=>PcStatus.ReadFilters());}
            catch(Exception) { /* OpenPc reports read errors with a retry action. */ }
            if(ending || request!=pickerCheck || !devicePicker.IsVisible)return;
            var card=status==null?PcCard.Review:status.Card;
            string text=card==PcCard.Update?status.UpdateLabel():
                card==PcCard.Saved?PcLabels.Saved:card==PcCard.Incomplete?PcLabels.Complete:
                card==PcCard.Review?I18n.T("راجع حماية الجهاز"):desktopDefaultText;
            desktopFilterHint.Text=text;
            desktopFilterHint.Foreground=BrushOf(card==PcCard.Saved?Green:card==PcCard.New?Muted:"#894609");
            desktopFilterHint.FontWeight=card==PcCard.New?FontWeights.Normal:FontWeights.SemiBold;
            AutomationProperties.SetHelpText(desktopChoice,card==PcCard.Update?status.UpdateMessage():text);
        }
        private void OpenPc(){ReadPc(null,false);}
        private void PcWait(int step,string title,string detail) {
            working=true;
            PcFrame(step,title);
            Line(detail,18,Muted,false,10);
            main.Children.Add(new ProgressBar{IsIndeterminate=true,Height=6,Foreground=BrushOf(Green),
                Background=BrushOf(Soft),Margin=new Thickness(0,24,0,0)});
        }
        private async void ReadPc(string note,bool warning,bool passed=false,bool checkCombined=false) {
            bool first=note==null;
            PcWait(first?0:2,first?I18n.T("نفحص حاسوبك"):I18n.T("نراجع حالة الحماية"),
                I18n.T("نتحقّق من إعدادات ويندوز وقواعد البحث في Brave وChrome وEdge."));
            try {
                var state=await Task.Run(()=>PcStatus.Read());
                working=false;
                if(checkCombined && !state.CombinedSettingsSaved) {
                    note=I18n.T("لم تكتمل كل الخيارات. راجع الحالة أدناه.");
                    warning=true;
                    passed=false;
                }
                PcOverview(state,note,warning,passed);
            } catch {
                working=false;
                PcFrame(first?0:2,I18n.T("تعذّر فحص الحاسوب"));
                imageSearchButton.Visibility=Visibility.Visible;
                Tip(I18n.T("لم نتمكّن من قراءة الإعدادات. راجع أذونات ويندوز وأعد المحاولة."),true);
                ActionButton(I18n.T("إعادة الفحص"),OpenPc,true);
                ActionButton(I18n.T("اختيار الجهاز"),ChooseDevice,false);
            }
        }
        private async void PcChange(PcOption selected,bool together=false) {
            if(working || !PcController.Valid(selected))return;
            bool upgrade=(selected&PcOption.UpdateTriple)!=0;
            bool triple=(selected&(PcOption.Triple|PcOption.UpdateTriple))!=0;
            bool browser=(selected&PcController.Browser)!=0;
            PcWait(1,upgrade?DesktopText.UpdateSites:I18n.T("تأكيد التثبيت"),I18n.T("راجع طلب ويندوز وتفاصيل الحماية في نافذة سِتر قبل الموافقة."));
            int result;
            try {result=await Task.Run(()=>PcController.Request(selected));}
            catch {result=3;}
            string note=result==2?I18n.T("لم يبدأ التثبيت. بقيت إعدادات الحماية كما هي."):
                result==3?I18n.T("تعذّر الحصول على إذن مسؤول ويندوز. لم يبدأ التثبيت."):
                result==4?I18n.T("هناك طلب حماية آخر قيد التنفيذ. انتظر اكتماله."):
                result!=0?(upgrade?I18n.T("لم يكتمل تحديث القواعد. أعد فحص الحماية للتحقّق من الإعدادات."):I18n.T("لم يكتمل التثبيت. راجع الحالة أدناه قبل المحاولة مجددًا.")):
                triple?I18n.T("نجح اختبار حجب المواقع والبحث الآمن.")+
                    (browser?"\n"+I18n.T("أعد فتح المتصفّحات لتطبيق القواعد الجديدة، ثم اختبر متصفّحك."):""):
                browser?I18n.T("أعد فتح المتصفّحات لتطبيق القواعد الجديدة، ثم اختبر متصفّحك."):
                I18n.T("نجح اختبار حجب المواقع والبحث الآمن.");
            ReadPc(note,result!=0 && result!=2,result==0 && (triple || (selected&PcOption.Family)!=0),
                result==0 && together);
        }
        private async void PcTest() {
            PcWait(2,I18n.T("نختبر حجب المواقع"),I18n.T("نتحقّق من التصفّح والبحث الآمن وحجب نطاق الاختبار دون فتح صفحات."));
            bool ok=false;
            try {ok=await Task.Run(()=>new PcHost().Test());}catch{ }
            ReadPc(ok?I18n.T("نجح اختبار حجب المواقع والبحث الآمن في Google عبر DNS."):
                I18n.T("لم نتأكد من الحجب والبحث الآمن معًا. راجع الاتصال وأعد الاختبار."),!ok,ok);
        }
        private CheckBox PcChoice(string title,string detail,bool selected) {
            var c=new CheckBox{Content=Txt(title,17,Ink,true),Cursor=Cursors.Hand,IsChecked=selected,
                HorizontalContentAlignment=HorizontalAlignment.Stretch,VerticalContentAlignment=VerticalAlignment.Center,
                Template=ConsentStyle(),FocusVisualStyle=null};
            AutomationProperties.SetName(c,title);
            Explain(c,title,detail);
            var row=Columns(0);
            row.ColumnDefinitions[0].Width=new GridLength(1,GridUnitType.Star);
            row.ColumnDefinitions[1].Width=GridLength.Auto;
            row.Margin=new Thickness(0,8,0,0);
            At(row,c,0);
            At(row,HintIcon("info",title,detail),1);
            main.Children.Add(row);return c;
        }

        private static string BrowserPath(string name) {
            string path=name=="Brave"?@"BraveSoftware\Brave-Browser\Application\brave.exe":
                name=="Chrome"?@"Google\Chrome\Application\chrome.exe":
                name=="Edge"?@"Microsoft\Edge\Application\msedge.exe":null;
            if(path==null)return null;
            foreach(var folder in new[]{Environment.SpecialFolder.ProgramFiles,Environment.SpecialFolder.ProgramFilesX86,
                Environment.SpecialFolder.LocalApplicationData}) {
                string root=Environment.GetFolderPath(folder);
                if(String.IsNullOrEmpty(root))continue;
                string exe=Path.Combine(root,path);
                if(File.Exists(exe))return exe;
            }
            return null;
        }
        private void BrowserCheck(WrapPanel tests,string browser,int count,bool older) {
            string exe=BrowserPath(browser);
            if(exe==null)return;
            bool saved=count==1000 && !older;
            // Policy readback is not a live browser test. The user observes the result.
            Row(I18n.T("كلمات ")+browser,saved?I18n.T("محفوظ"):older?I18n.T("يتوفّر تحديث"):count==0?I18n.T("غير مضبوطة"):I18n.T("قائمة ناقصة"),saved,saved);
            if(!saved)return;
            var test=Btn(I18n.T("اختبار ")+browser,delegate {
                try {
                    Process.Start(new ProcessStartInfo(exe,PcBrowser.TestUrl){UseShellExecute=false});
                } catch {
                    MessageBox.Show(this,I18n.T("تعذّر فتح ")+browser+I18n.T(" للاختبار."),I18n.T("سِتر"));
                }
            },1);
            AutomationProperties.SetAutomationId(test,"Sitr.Test."+browser);
            test.MinHeight=40;
            test.Padding=new Thickness(12,4,12,4);
            test.Margin=new Thickness(0,4,8,0);
            Explain(test,I18n.T("اختبار ")+browser,I18n.T("نفتح عبارة اختبار آمنة. ظهور رسالة حظر من المشرف يعني النجاح. إذا ظهرت نتائج، أعد فتح المتصفّح وجرّب مجددًا."));
            tests.Children.Add(test);
        }
        private void PcSearch() {
            PcFrame(pcStage,I18n.T("بحث عبر سِتر"),pcComplete);
            var label=Columns(40);
            label.Margin=new Thickness(0,12,0,0);
            At(label,HintIcon("search",I18n.T("فحص الكلمات"),I18n.T("يفحص سِتر العبارة على الحاسوب قبل إرسالها إلى محرّك البحث الذي تختاره.")),0);
            At(label,Txt(I18n.T("عبارة البحث"),17,Ink,true),1);
            main.Children.Add(label);
            var input=new TextBox {
                MaxLength=400,IsUndoEnabled=false,FontSize=18,MinHeight=48,
                Foreground=BrushOf(Ink),Background=BrushOf(White),BorderBrush=BrushOf(Green),
                Padding=new Thickness(10,6,10,6),Margin=new Thickness(0,6,0,4),
                VerticalContentAlignment=VerticalAlignment.Center
            };
            AutomationProperties.SetName(input,I18n.T("عبارة البحث"));
            main.Children.Add(input);
            var feedback=Line("",16,"#8B3926",true,8);
            AutomationProperties.SetLiveSetting(feedback,AutomationLiveSetting.Polite);
            Tip(I18n.T("يفحص سِتر الصور داخل المعرض فقط. قد يخطئ الفحص."),false,"shield");
            Line(I18n.T("يفتح Google في المتصفّح. قد يحتفظ محرّك البحث بعبارتك."),16,Muted,false,8);
            Action<bool> submit=delegate(bool images) {
                string query=input.Text.Trim();
                string url=PcBrowser.SearchUrl(query);
                if(url==null) {
                    feedback.Text=String.IsNullOrWhiteSpace(input.Text)?I18n.T("اكتب عبارة للبحث."):I18n.T("منع سِتر هذه العبارة قبل إرسالها. جرّب بحثًا آخر.");
                    input.SelectAll();
                    input.Focus();
                    feedback.BringIntoView();
                    return;
                }
                input.Clear();
                if(images)PcImages.Open(this,query);
                else Browse(url);
            };
            input.TextChanged+=delegate {feedback.Text="";};
            input.KeyDown+=(o,e)=>{if(e.Key==Key.Enter){e.Handled=true;submit(true);}};
            input.Loaded+=delegate {input.Focus();};
            input.Unloaded+=delegate {input.Clear();};
            Explain(ActionButton(I18n.T("صور Bing مع الفحص"),()=>submit(true),true),I18n.T("فحص الصور"),I18n.T("يراجع سِتر مصدر الصورة ووصفها ويفحصها على الحاسوب. إذا تعذّر الفحص تبقى الصورة مخفية."));
            Explain(ActionButton(I18n.T("بحث Google"),()=>submit(false),false),I18n.T("بحث Google"),I18n.T("يفحص سِتر العبارة، ثم يفتح النتائج في المتصفّح الخارجي."));
            ActionButton(I18n.T("رجوع"),OpenPc,false);
            footer.Text=I18n.T("اضغط Enter للبحث عن صور مع الفحص.");
        }

        // Keep the individual choices available separately from the combined action.
        private static PcOption PcAvailable(PcStatus s) {
            return s.Browsers.Ready | (s.CanInstall?PcOption.Family:PcOption.None);
        }
        private void ShowPc(PcStatus s,string message,bool warning) {
            PcOverview(s,message,warning,false);
        }

        private static string PcApplyLabel(PcAction action,PcOption plan) {
            if(action==PcAction.ApplyAvailable)return I18n.T("تطبيق المتاح");
            if(action==PcAction.Update)
                return plan==PcOption.UpdateTriple?DesktopText.UpdateSites:
                    plan==PcOption.Words?I18n.T("تحديث فلتر الكلمات"):I18n.T("تحديث القواعد");
            if(plan==PcOption.Triple)return I18n.T("تثبيت الفحص الثلاثي");
            if(plan==PcOption.YouTube)return I18n.T("تثبيت تقييد يوتيوب");
            if(plan==PcOption.Safe)return I18n.T("تثبيت البحث الآمن");
            if(plan==PcOption.Words)return I18n.T("تثبيت فلتر الكلمات");
            return action==PcAction.Activate?I18n.T("تفعيل الحماية معًا"):PcLabels.Complete;
        }

        private void PcOverview(PcStatus s,string message,bool warning,bool passed) {
            var b=s.Browsers;
            var dns=s.Dns;
            var plan=s.CombinedOptions;
            var action=s.NextAction;
            bool unknown=dns==null, triple=s.TripleRunning;
            bool family=!unknown && dns.Family && !dns.Conflict;
            bool different=s.Engine==PcEngine.RunningDifferent || s.SiteUpdate;
            bool review=!triple && s.Engine!=PcEngine.Absent;
            bool complete=passed && !warning && s.CombinedSettingsSaved;
            PcFrame(action==PcAction.Test?2:0,I18n.T("حماية الحاسوب"),complete);
            imageSearchButton.Visibility=Visibility.Visible;
            if(s.FilterUpdate)Tip(s.UpdateMessage(),true,"info").FontWeight=FontWeights.SemiBold;
            if(message!=null)Tip(message,warning,warning?"warning":passed?"check":"info");

            var frame=PanelBox("#F5F9F8",15);
            frame.Margin=new Thickness(0,12,0,3);frame.Padding=new Thickness(15,8,15,8);
            summary=new StackPanel();
            var title=Columns(31);At(title,Glyph("screen",Green,21),0);
            At(title,Txt(I18n.T("جميع مستخدمي ويندوز"),16,Ink,true),1);
            summary.Children.Add(title);
            frame.Child=summary;main.Children.Add(frame);
            // The service may be answering via its fallback. Running is not a provider health check.
            Row(I18n.T("فلتر المواقع"),s.SiteUpdate?I18n.T("يتوفّر تحديث"):unknown?I18n.T("تعذّر فحص DNS"):review?I18n.T("الفحص الثلاثي يحتاج مراجعة"):triple?DesktopText.ResolverRunning:
                dns.TriplePending?I18n.T("الفحص الثلاثي يحتاج مراجعة"):dns.Conflict?I18n.T("سياسة DNS سابقة"):
                family?(dns.Owned?I18n.T("فلتر سِتر العائلي"):"CleanBrowsing Family"):I18n.T("متاح للتثبيت"),
                !review && family,triple || (!review && !unknown && !dns.HasRoot && !dns.Conflict),
                triple?DesktopText.ResolverHint:I18n.T("يفحص DNS أسماء المواقع. اختبر الحجب للتأكّد من استجابة الفلتر على شبكتك."),"shield");
            bool anyWords=b.BraveCount+b.ChromeCount+b.EdgeCount>0;
            bool conflict=(b.Conflicts&PcOption.Words)!=0;
            Row(I18n.T("فلتر الكلمات"),s.WordsSaved?I18n.T("القواعد محفوظة"):b.OlderWords?I18n.T("يتوفّر تحديث"):
                conflict?I18n.T("سياسة سابقة مختلفة"):anyWords?I18n.T("بعض القواعد ناقصة"):I18n.T("متاح للتثبيت"),
                false,s.WordsSaved || (!conflict && !anyWords && !b.OlderWords),
                I18n.T("تشمل القواعد روابط البحث المباشرة في Brave وChrome وEdge. قد تمرّ نتائج تتغيّر داخل الصفحة."),"file");
            ArrangeSummary(shell.ActualHeight>0?shell.ActualHeight:Height-39);

            // Keep warnings, consent implications and missing steps visible even when details are folded.
            PcNotices(s);
            if(plan!=PcOption.None) {
                var names=new List<string>();
                if((plan&(PcOption.Triple|PcOption.UpdateTriple))!=0)names.Add(I18n.T("الفحص الثلاثي"));
                if((plan&PcOption.Words)!=0)names.Add(I18n.T("فلتر الكلمات"));
                if((plan&PcOption.Safe)!=0)names.Add(I18n.T("البحث الآمن"));
                if((plan&PcOption.YouTube)!=0)names.Add(I18n.T("تقييد يوتيوب"));
                Line(String.Join("  ·  ",names),16,Ink,true,12);
            }
            if(s.CanStart)Line(PcLabels.TripleIntro,15,Muted,false,7);
            else if(triple || (different && !unknown && dns.Triple))
                Line(I18n.T("تُرسل أسماء النطاقات مشفّرة إلى CleanBrowsing وCloudflare Family وAdGuard Family.")+
                    (triple?" "+DesktopText.ResolverFallback:""),15,Muted,false,7);

            var tests=new WrapPanel();
            var details=PcDetails(s,tests);
            if(tests.Children.Count>0) {
                Line(I18n.T("لاختبار الكلمات، اختر متصفّحًا. ظهور رسالة الحظر يعني النجاح."),15,Muted,false,12);
                main.Children.Add(tests);
            }
            main.Children.Add(details);
            PrivacyLink();

            Button primary;
            if(action==PcAction.Test) {
                primary=ActionButton(I18n.T("اختبار حجب المواقع"),PcTest,true);
                Explain(primary,I18n.T("اختبار المواقع"),I18n.T("نفحص حجب نطاق تجريبي والبحث الآمن عبر DNS دون فتح صفحات. اختبر الكلمات من زر المتصفّح."));
            } else if(action==PcAction.Recheck)primary=ActionButton(I18n.T("إعادة الفحص"),OpenPc,true);
            else primary=ActionButton(PcApplyLabel(action,plan),()=>PcChange(plan,true),true);
            AutomationProperties.SetAutomationId(primary,"Sitr.PcPrimary");
            ActionButton(I18n.T("اختيار الجهاز"),ChooseDevice,false);
            footer.Text=plan!=PcOption.None?I18n.T("يلزم إذن المسؤول. لا يمكن إلغاء الحماية من المساعد."):
                action==PcAction.Test?I18n.T("اختبار المواقع لا يشمل كلمات البحث."):"";
        }

        private void PcNotices(PcStatus s) {
            var b=s.Browsers;
            var dns=s.Dns;
            if(b.Conflicts!=0 || b.HasAllowList)
                Tip(I18n.T("سنحافظ على سياسات المتصفّحات الأخرى. قد تبقى بعض المواقع مسموحة."),true);
            if(dns==null)Tip(I18n.T("تعذّر فحص DNS. يمكنك ضبط المتصفّحات وحدها."),true);
            else if((s.Engine==PcEngine.RunningDifferent || s.SiteUpdate) && !s.CanUpdateSites)Tip(I18n.T("إصدار الخدمة مختلف. راجع مسؤول ويندوز للتحقق من خدمة سِتر."),true);
            else if(!s.TripleRunning && !s.CanUpdateSites && (dns.TriplePending || s.Engine==PcEngine.Stopped || s.Engine==PcEngine.FileOnly || s.Engine==PcEngine.Running))
                Tip(I18n.T("تعذّر تأكيد عمل الفحص الثلاثي. أعد الفحص، وإذا استمرت المشكلة فراجع مسؤول ويندوز."),true);
            else if(dns.Conflict || s.Engine==PcEngine.Foreign)
                Tip(I18n.T("لن نستبدل قاعدة DNS أو خدمة لا يمكن التأكّد من ملكيتها."),true);
            if(dns!=null && dns.Exceptions>0)
                Line(I18n.T("قد تتجاوز بعض المواقع الفحص بسبب استثناءات DNS (")+dns.Exceptions.ToString(CultureInfo.InvariantCulture)+").",15,Muted,false,7);
        }

        private Expander PcDetails(PcStatus s,WrapPanel tests) {
            string label=I18n.T("تفاصيل الحماية");
            var panel=new Expander {
                Header=Txt(label,17,Green,true), IsExpanded=false,
                HorizontalContentAlignment=HorizontalAlignment.Stretch,
                Margin=new Thickness(0,12,0,0), Padding=new Thickness(6,4,6,6)
            };
            AutomationProperties.SetName(panel,label);
            AutomationProperties.SetAutomationId(panel,"Sitr.PcDetails");
            summary=new StackPanel();
            panel.Content=summary;
            var b=s.Browsers;
            bool safe=((b.Ready|b.Conflicts)&PcOption.Safe)==0;
            Row(I18n.T("البحث الآمن"),safe?I18n.T("محفوظ"):(b.Conflicts&PcOption.Safe)!=0?I18n.T("سياسة سابقة مختلفة"):I18n.T("متاح للتثبيت"),safe,!safe,
                I18n.T("تطبّق المتصفّحات البحث الآمن في Google وBing حيثما يتوفّر."),"search");
            bool video=((b.Ready|b.Conflicts)&PcOption.YouTube)==0;
            Row(I18n.T("تقييد يوتيوب"),video?I18n.T("محفوظ"):(b.Conflicts&PcOption.YouTube)!=0?I18n.T("سياسة سابقة مختلفة"):I18n.T("متاح للتثبيت"),video,!video,
                I18n.T("يفرض التقييد المعتدل في المتصفّحات حتى عند استثناء يوتيوب من فلتر المواقع."),"lock");
            if(b.ChromeCount+b.BraveCount+b.EdgeCount>0 || b.OlderWords) {
                BrowserCheck(tests,"Brave",b.BraveCount,b.OlderBrowsers.Contains("Brave"));
                BrowserCheck(tests,"Chrome",b.ChromeCount,b.OlderBrowsers.Contains("Chrome"));
                BrowserCheck(tests,"Edge",b.EdgeCount,b.OlderBrowsers.Contains("Edge"));
            }
            ArrangeSummary(shell.ActualHeight>0?shell.ActualHeight:Height-39);
            var links=new WrapPanel{ Margin=new Thickness(0,6,0,0) };
            if(PcAvailable(s)!=PcOption.None || s.CanStart || s.CanUpdateSites)
                links.Children.Add(Btn(I18n.T("خيارات إضافية"),()=>PcOptions(s),1));
            if(s.NextAction!=PcAction.Test) {
                var check=Btn(I18n.T("اختبار حجب المواقع"),PcTest,2);
                Explain(check,I18n.T("اختبار المواقع"),I18n.T("نفحص حجب نطاق تجريبي والبحث الآمن عبر DNS دون فتح صفحات. اختبر الكلمات من زر المتصفّح."));
                links.Children.Add(check);
            }
            if(s.NextAction!=PcAction.Recheck)links.Children.Add(Btn(I18n.T("إعادة فحص الإعدادات"),OpenPc,2));
            summary.Children.Add(links);
            return panel;
        }

        private void PcOptions(PcStatus s) {
            var available=PcAvailable(s);
            if(available==PcOption.None && !s.CanStart && !s.CanUpdateSites) {ShowPc(s,null,false);return;}
            PcFrame(1,I18n.T("اختيار الحماية"));
            Line(I18n.T("تسري الإضافات على جميع مستخدمي ويندوز."),16,Muted,false,4);
            PrivacyLink();
            var choices=new Dictionary<PcOption,CheckBox>();
            Action<PcOption,string,string,string> offer=(option,label,detail,button)=>{
                if((available&option)==0)return;
                if(available==option) {
                    Tip(label+"\n"+detail,false,"shield");
                    ActionButton(button,()=>PcChange(option),true);
                } else choices[option]=PcChoice(label,detail,option!=PcOption.YouTube);
            };
            offer(PcOption.Family,I18n.T("فلتر العائلة عبر CleanBrowsing Family"),I18n.T("يوجّه DNS إلى فلتر العائلة في ويندوز. قد تصل أسماء النطاقات دون تشفير."),I18n.T("تثبيت فلتر العائلة"));
            if(choices.ContainsKey(PcOption.Family))Line(I18n.T("قد تصل أسماء النطاقات دون تشفير."),15,Muted,false,3);
            offer(PcOption.Words,s.Browsers.OlderWords?I18n.T("تحديث فلتر كلمات البحث"):I18n.T("فلتر كلمات البحث"),I18n.T("يحجب سِتر مسارات وعبارات بحث محدّدة عبر المواقع. قد يظهر محتوى يُحمّل لاحقًا. فحص الصور داخل سِتر فقط."),s.Browsers.OlderWords?I18n.T("تحديث فلتر الكلمات"):I18n.T("تثبيت فلتر الكلمات"));
            offer(PcOption.Safe,I18n.T("البحث الآمن عبر DNS ويندوز"),I18n.T("يشغّل البحث الآمن في Brave وChrome وEdge ويستخدم إعدادات DNS في ويندوز."),I18n.T("تثبيت البحث الآمن"));
            offer(PcOption.YouTube,I18n.T("تقييد يوتيوب  •  اختياري"),I18n.T("يفرض الوضع المعتدل في المتصفّحات حتى عند استثناء يوتيوب من DNS."),I18n.T("تثبيت تقييد يوتيوب"));
            if(choices.Count>0) {
                Func<PcOption> selection=delegate {
                    var options=PcOption.None;
                    foreach(var pair in choices)if(pair.Value.IsChecked==true)options|=pair.Key;
                    return options;
                };
                var apply=ActionButton(I18n.T("تثبيت المحدّد"),()=>PcChange(selection()),true);
                apply.IsEnabled=selection()!=0;
                foreach(var choice in choices.Values) {
                    choice.Checked+=(o,e)=>apply.IsEnabled=selection()!=0;
                    choice.Unchecked+=(o,e)=>apply.IsEnabled=selection()!=0;
                }
            }
            if(s.CanStart) {
                Line(I18n.T("الفحص الثلاثي اختياري ومستقل"),17,Ink,true,14);
                Line(PcLabels.TripleIntro,15,Muted,false,2);
                ActionButton(I18n.T("تثبيت الفحص الثلاثي"),()=>PcChange(PcOption.Triple),available==PcOption.None);
            }
            if(s.CanUpdateSites)Explain(ActionButton(DesktopText.UpdateSites,()=>PcChange(PcOption.UpdateTriple),available==PcOption.None),
                DesktopText.UpdateSites,DesktopText.UpdateSitesInfo);
            if((available&PcController.Browser)!=0)
                Line(I18n.T("قد لا تنطبق بعض القواعد على ملف Edge المرتبط بحساب Microsoft."),15,Muted,false,8);
            ActionButton(I18n.T("رجوع"),()=>ShowPc(s,null,false),false);
            footer.Text=I18n.T("يلزم إذن المسؤول. لا يمكن إلغاء الحماية من المساعد.");
        }
    }
}
