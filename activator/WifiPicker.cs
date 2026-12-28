using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.Linq;
using System.Security;
using System.Security.Cryptography;
using System.Text.RegularExpressions;
using System.Windows;
using System.Windows.Automation;
using System.Windows.Controls;
using System.Windows.Input;
using System.Windows.Media;
using System.Windows.Threading;

namespace Sitr.Activation
{
    internal sealed partial class AssistantWindow
    {
        private Action closeDiscovery;
        private Action<double> fitInvitation;

        private Border ConnectionOptions(bool wifi) {
            var panel=PanelBox("#EFF6F4",15);
            panel.Padding=new Thickness(3);
            panel.Margin=new Thickness(0,6,0,9);
            var grid=Columns(0);
            grid.ColumnDefinitions[0].Width=new GridLength(1,GridUnitType.Star);
            for(int i=0;i<2;i++) {
                bool wireless=i==1, selected=wireless==wifi;
                string label=wireless?I18n.T("لاسلكيًا"):I18n.T("كابل USB");
                Action select=wireless?(Action)WirelessPage:Intro;
                var button=Btn(label,selected?(Action)delegate{}:select,selected?0:1);
                button.MinHeight=42;button.Margin=new Thickness(0);
                button.Padding=new Thickness(8,4,8,4);
                button.BorderThickness=new Thickness(0);
                var row=new StackPanel { Orientation=Orientation.Horizontal };
                var icon=Glyph(wireless?"wifi":"plug",selected?White:Green,21,button);
                icon.Margin=new Thickness(0,0,8,0);
                row.Children.Add(icon);
                row.Children.Add(Txt(label,18,selected?White:Green,true));
                button.Content=row;
                Explain(button,label,wireless?I18n.T("لأندرويد ١١ فأحدث. استخدم ماسح التصحيح اللاسلكي أو رمز الإقران من ٦ أرقام."):
                    I18n.T("وصّل الهاتف بكابل يدعم نقل البيانات وامنح الإذن لحاسوب موثوق."));
                if(!selected)button.Background=Brushes.Transparent;
                else {
                    button.Focusable=false;button.Cursor=Cursors.Arrow;
                }
                At(grid,button,i);
            }
            panel.Child=grid;main.Children.Add(panel);
            return panel;
        }

        // The QR name is a one-time mDNS rendezvous, never a Windows or Android identifier.
        private static void RandomChars(int count,Action<char> append) {
            const string alphabet="ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789";
            byte[] bytes=new byte[32];
            try {
                using(var rng=RandomNumberGenerator.Create()) {
                    while(count>0) {
                        rng.GetBytes(bytes);
                        foreach(byte value in bytes) {
                            if(value>=248)continue;
                            append(alphabet[value%62]);
                            if(--count==0)break;
                        }
                    }
                }
            } finally { Array.Clear(bytes,0,bytes.Length); }
        }
        internal static string QrCredentials(SecureString secret) {
            var name=new System.Text.StringBuilder("studio-");
            RandomChars(10,c=>name.Append(c));
            RandomChars(16,secret.AppendChar);
            secret.MakeReadOnly();
            return name.ToString();
        }

        // Query only the chosen, authenticated transport. The user-set name is display
        // text, never command input, a persistent alias, or proof of device identity.
        internal static Target NamedPhone(IBridge api,Target phone) {
            try {
                if(!phone.Same(api.Devices().SingleOrDefault()))return phone;
                Reply name=api.Send(phone,"shell settings get global device_name",3500);
                if(name.Ok && !String.Equals(name.Text,"null",StringComparison.OrdinalIgnoreCase) &&
                   !String.Equals(name.Text.Replace('-',' '),phone.Model,StringComparison.OrdinalIgnoreCase) &&
                   !Regex.IsMatch(name.Text,@"\A(?:error|unknown command|permission deni(?:ed|al))\b",RegexOptions.IgnoreCase) &&
                   Regex.IsMatch(name.Text,@"\A[\p{L}\p{N}][\p{L}\p{M}\p{N} ._()'’\-]{0,39}\z") &&
                   phone.Same(api.Devices().SingleOrDefault()))phone.WifiName=name.Text;
            } catch(Exception) { /* Older phones may expose only the model. */ }
            return phone;
        }

        private static Border WifiAvatar(string glyph) {
            var medal=PanelBox("#C9F4E3",26);
            medal.Width=medal.Height=50;medal.Child=Glyph(glyph,Pine,26);
            medal.VerticalAlignment=VerticalAlignment.Center;
            return medal;
        }
        private static FrameworkElement WifiInstruction(string number,string title,string description,Button shortcut=null) {
            var line=Columns(32);line.Margin=new Thickness(0,13,0,0);
            var circle=PanelBox(White,14);circle.Width=circle.Height=27;
            circle.VerticalAlignment=VerticalAlignment.Top;
            var digit=Txt(number,16,Green,true);
            digit.TextAlignment=TextAlignment.Center;circle.Child=digit;
            At(line,circle,0);
            var copy=new StackPanel{Margin=new Thickness(6,0,0,0)};
            copy.Children.Add(Txt(title,18,Ink,true));
            copy.Children.Add(Txt(description,16,Muted,false));
            if(shortcut!=null)copy.Children.Add(shortcut);
            At(line,copy,1);
            return line;
        }
        private static Grid WifiProfile(string glyph,string label,string name) {
            var row=Columns(54);
            At(row,WifiAvatar(glyph),0);
            var words=new StackPanel{ VerticalAlignment=VerticalAlignment.Center, Margin=new Thickness(8,0,5,0) };
            var title=Txt(name,20,Ink,true);
            title.TextWrapping=TextWrapping.NoWrap;title.TextTrimming=TextTrimming.CharacterEllipsis;
            words.Children.Add(title);
            words.Children.Add(Txt(label,15,Green,true));
            At(row,words,1);
            return row;
        }
        private void PairingPanel(Image image,TextBlock timer,Border options,StackPanel peers) {
            var panel=PanelBox("#EFF9F5",18);
            panel.BorderThickness=new Thickness(1);panel.BorderBrush=BrushOf("#DAEEE6");
            panel.Padding=new Thickness(14,14,14,14);
            panel.Margin=new Thickness(0,12,0,4);
            var row=Columns(0);
            row.ColumnDefinitions[0].Width=new GridLength(1,GridUnitType.Star);
            row.ColumnDefinitions[1].Width=GridLength.Auto;
            var guide=new StackPanel { VerticalAlignment=VerticalAlignment.Center };
            guide.Children.Add(WifiProfile("screen",I18n.T("هذا الحاسوب"),Environment.MachineName));
            guide.Children.Add(WifiInstruction(I18n.T("١"),I18n.T("افتح التصحيح اللاسلكي"),I18n.T("اضغط على اسمه في خيارات المطوّر."),
                SetupButton(SetupPage.Wifi,()=>WirelessPicker(true))));
            guide.Children.Add(WifiInstruction(I18n.T("٢"),I18n.T("اختر «إقران جهاز برمز QR»"),I18n.T("امسح الرمز بماسح الإعدادات فقط.")));
            At(row,guide,0);
            var qr=new StackPanel { VerticalAlignment=VerticalAlignment.Center,Margin=new Thickness(14,0,0,0) };
            var paper=PanelBox(White,15);paper.Child=image;qr.Children.Add(paper);
            timer.TextAlignment=TextAlignment.Center;
            timer.Margin=new Thickness(0,4,0,0);qr.Children.Add(timer);
            At(row,qr,1);
            panel.Child=row;main.Children.Add(panel);
            // Keep the complete square in view on short windows. Switch to four
            // pixels per module there, retaining the full white margin.
            fitInvitation=height=>{
                bool small=height<570;
                options.Visibility=small?Visibility.Collapsed:Visibility.Visible;
                panel.Padding=new Thickness(small?7:14);
                panel.Margin=new Thickness(0,small?4:12,0,4);
                image.Height=image.Width=small?180:225;
                if(small && main.Children.IndexOf(peers)<main.Children.IndexOf(panel)) {
                    main.Children.Remove(peers);main.Children.Insert(main.Children.IndexOf(panel)+1,peers);
                } else if(!small && main.Children.IndexOf(peers)>main.Children.IndexOf(panel)) {
                    main.Children.Remove(peers);main.Children.Insert(main.Children.IndexOf(panel),peers);
                }
            };
            fitInvitation(shell.ActualHeight>0?shell.ActualHeight:Height-39);
        }

        private void PeerCard(StackPanel host,WifiPeer peer,bool distinguish) {
            var phone=peer.Connected;
            string title=phone==null?I18n.T("هاتف أندرويد"):String.IsNullOrEmpty(phone.Model)?"Android":phone.Model;
            string detail=phone!=null?(distinguish?I18n.T("متصل مسبقًا  ·  ")+peer.Address.Split(':')[0]:I18n.T("متصل مسبقًا عبر الواي فاي")):
                distinguish?I18n.T("طابق العنوان  ·  \u2066")+WirelessSession.PairAddress(peer.Address,peer.Port)+"\u2069":
                I18n.T("طابق منفذ الإقران  ·  ")+peer.Port;
            var card=WifiProfile("phone",detail,title);
            card.Margin=new Thickness(12,8,12,8);
            card.ColumnDefinitions.Add(new ColumnDefinition { Width=GridLength.Auto });
            var action=Columns(0);
            string label=phone==null?I18n.T("إدخال الرمز"):I18n.T("فحص الهاتف");
            var arrow=Glyph("next",Green,21);arrow.Margin=new Thickness(7,0,0,0);
            At(action,Txt(label,16,Green,true),0);At(action,arrow,1);
            At(card,action,2);
            var button=new Button { Template=DeviceTemplate(),Cursor=Cursors.Hand,FocusVisualStyle=null,
                Content=card,HorizontalContentAlignment=HorizontalAlignment.Stretch };
            AutomationProperties.SetName(button,title+"، "+detail+"، "+label);
            button.Click+=(s,e)=>{
                if(working || closeDiscovery==null)return;
                if(phone==null)AskCode(peer);
                else ConnectNearby(peer,null,null);
            };
            host.Children.Add(button);
        }

        // Only the open wireless page reads the local service list. A QR scan is the
        // selection, whereas existing connections and six-digit offers need a click.
        private void WirelessPicker(bool qr,bool connectedOnly=false) {
            Page(0,connectedOnly?I18n.T("الهواتف المقترنة"):I18n.T("الاتصال لاسلكيًا"),null,true);
            var options=ConnectionOptions(true);
            Line(I18n.T("أبقِ الجهازين على شبكة واي فاي واحدة."),17,Muted,false,0);
            var peers=new StackPanel();
            if(qr)main.Children.Add(peers);
            var image=new Image {Width=225,Height=225,SnapsToDevicePixels=true,FlowDirection=FlowDirection.LeftToRight};
            RenderOptions.SetBitmapScalingMode(image,BitmapScalingMode.NearestNeighbor);
            AutomationProperties.SetName(image,I18n.T("رمز إقران هذا الحاسوب بالهاتف، متاح أيضًا برمز من ستة أرقام"));
            var clock=Txt("",15,Green,true);
            var secret=new SecureString();
            string name=null;
            if(qr) {
                try {
                    name=QrCredentials(secret);
                    image.Source=PairingQr.Render(name,secret);
                } catch(Exception) {
                    secret.Dispose();
                    WirelessProblem(I18n.T("لم نتمكّن من عرض الرمز. جرّب الإقران بالأرقام."),true);
                    return;
                }
                PairingPanel(image,clock,options,peers);
            } else if(connectedOnly) {
                Step(I18n.T("١"),I18n.T("فعّل التصحيح اللاسلكي"),I18n.T("اختر هاتفك من القائمة."),"wifi",I18n.T("إذا لم يظهر، تحقّق من الشبكة ثم أعد الإقران بالرمز أو بالأرقام."));
                main.Children.Add(peers);
            } else {
                SetupStep(I18n.T("١"),I18n.T("افتح التصحيح اللاسلكي"),I18n.T("مكانه في «خيارات المطوّر»"),"toggle",SetupPage.Wifi,()=>WirelessPicker(false));
                Step(I18n.T("٢"),I18n.T("اختر «إقران جهاز باستخدام رمز إقران»"),I18n.T("أبقِ الأرقام ظاهرة واختر هاتفك هنا."),"phone",I18n.T("اكتب الأرقام الستة في المساعد. إذا انتهت المهلة أعد فتح نافذة الإقران على الهاتف."));
                main.Children.Add(peers);
            }
            var status=Line("",16,Green,true,3);
            AutomationProperties.SetLiveSetting(status,AutomationLiveSetting.Polite);
            string waiting=connectedOnly?I18n.T("نبحث عن هاتف متصل مسبقًا…"):qr?I18n.T("بانتظار مسح الرمز…"):I18n.T("ننتظر فتح نافذة الإقران على الهاتف…");
            status.Text=waiting;
            footer.Text=connectedOnly?I18n.T("تأكّد من اسم هاتفك قبل الفحص."):qr?I18n.T("يمنح الإقران هذا الحاسوب صلاحية تصحيح الأخطاء."):I18n.T("أدخل الرمز على حاسوب تثق به فقط.");
            ActionButton(qr?I18n.T("رمز من ٦ أرقام"):I18n.T("إظهار رمز الإقران"),()=>WirelessPicker(!qr),true);
            if(connectedOnly)ActionButton(I18n.T("رمز من ٦ أرقام"),()=>WirelessPicker(false),false);
            else ActionButton(I18n.T("مساعدة الاتصال"),()=>WirelessHelp(qr),false);
            ActionButton(I18n.T("رجوع"),WirelessPage,false);
            var api=new Bridge(toolsPath);
            var elapsed=Stopwatch.StartNew();
            var expiry=new DispatcherTimer {Interval=TimeSpan.FromSeconds(1)};
            int duration=qr?180:300;
            Action refreshTime=()=>{
                int left=duration-(int)elapsed.Elapsed.TotalSeconds;
                if(left<=0) {
                    if(connectedOnly) { WirelessPage();return; }
                    WirelessProblem(qr?I18n.T("انتهت صلاحية رمز الإقران. اعرض رمزًا جديدًا عندما يكون هاتفك جاهزًا."):
                        I18n.T("توقّف البحث عن الهواتف. افتح نافذة الإقران وأعد البحث."),qr);
                } else if(qr)clock.Text=I18n.T("متبقٍ ")+(left/60)+":"+(left%60).ToString("00");
            };
            expiry.Tick+=(s,e)=>refreshTime();
            refreshTime();expiry.Start();
            string previous=null,conflict=null;
            int errors=0;
            Watch(2,()=>{
                try { return api.Nearby(name); }
                catch(WirelessSession.QrConflict ex) { conflict=ex.Message;return null; }
                catch(Exception) { return null; }
            },items=>{
                if(elapsed.Elapsed.TotalSeconds>=duration) { refreshTime();return; }
                if(conflict!=null) { WirelessProblem(conflict,true);return; }
                if(items==null) {
                    previous=null;peers.Children.Clear();
                    status.Visibility=Visibility.Visible;
                    if(++errors>=3)WirelessProblem(I18n.T("تعذّر اكتشاف الهواتف. تأكّد من شبكة الواي فاي وأدوات أندرويد."),qr);
                    else status.Text=I18n.T("نعيد التحقّق من اتصال الشبكة…");
                    return;
                }
                errors=0;
                if(qr) {
                    var scans=items.Where(p=>p.Connected==null && p.PairingId==name).ToList();
                    if(scans.Count==1) {
                        if(WindowState==WindowState.Minimized || !IsVisible)return;
                        ConnectNearby(scans[0],name,secret.Copy());
                        return;
                    }
                    if(scans.Count>1) {
                        WirelessProblem(I18n.T("ظهر أكثر من هاتف للرمز نفسه. اعرض رمزًا جديدًا لهاتف واحد."),true);
                        return;
                    }
                }
                var cards=items.Where(p=>(!qr && !connectedOnly) || p.Connected!=null).OrderBy(p=>p.Connected!=null)
                    .ThenBy(p=>p.Address,StringComparer.Ordinal).ToList();
                string key=String.Join("\n",cards.Select(p=>p.Address+"|"+p.Id+"|"+p.PairingId+"|"+p.Port+"|"+
                    (p.Connected==null?"":p.Connected.Serial+"|"+p.Connected.Model+"|"+p.Connected.Transport)));
                if(previous==key)return;
                previous=key;
                peers.Children.Clear();
                foreach(var p in cards)PeerCard(peers,p,cards.Count>1);
                status.Visibility=qr && cards.Count>0?Visibility.Collapsed:Visibility.Visible;
                status.Text=cards.Count==0?waiting:I18n.T("اختر هاتفك من القائمة.");
            },limited:false,immediate:true);
            closeDiscovery=()=>{
                expiry.Stop();
                fitInvitation=null;
                image.Source=null;
                secret.Dispose();
            };
        }

        private void ConnectNearby(WifiPeer peer,string name,SecureString secret) {
            bool existing=peer.Connected!=null;
            var api=new Bridge(toolsPath);
            Run(1,existing?I18n.T("نتحقّق من الهاتف المحدّد"):I18n.T("نُقرن الهاتف بهذا الحاسوب"),()=>{
                using(secret) {
                    var selected=existing?api.SelectWifi(peer):name==null?api.PairCode(peer,secret):api.PairQr(peer,name,secret);
                    return NamedPhone(api,selected);
                }
            },target=>OnWirelessConnected(api,target),message=>{
                if(api.HasWireless) {
                    bridge=api;
                    WirelessWarning(WirelessPage);
                } else WirelessProblem(message,existing || name!=null);
            });
        }
        private void AskCode(WifiPeer peer) {
            Page(0,I18n.T("أدخل رمز الإقران"),I18n.T("أبقِ نافذة الإقران مفتوحة على هاتفك."),true);
            var info=WifiProfile("phone",I18n.T("عنوان الإقران  ·  \u2066")+WirelessSession.PairAddress(peer.Address,peer.Port)+"\u2069",I18n.T("هاتف أندرويد"));
            info.Margin=new Thickness(0,15,0,0);main.Children.Add(info);
            var code=new PasswordBox { MaxLength=6 };
            WirelessField(code,I18n.T("الأرقام الستة الظاهرة على الهاتف"));
            var warning=WirelessMessage();
            footer.Text=I18n.T("رمز لمرة واحدة. لا تشاركه مع أحد.");
            ActionButton(I18n.T("إقران وفحص الهاتف"),()=>{
                var secret=code.SecurePassword;code.Clear();
                if(!WirelessSession.Code(secret,null)) {
                    secret.Dispose();
                    AlertField(warning,code,I18n.T("أدخل أرقام الإقران الستة كما تظهر على الهاتف."));return;
                }
                ConnectNearby(peer,null,secret);
            },true).IsDefault=true;
            ActionButton(I18n.T("رجوع"),()=>{code.Clear();WirelessPicker(false);},false);
            if(IsActive)code.Focus();
        }
        private void WirelessProblem(string message,bool qr) {
            Page(0,I18n.T("أعد الاتصال لاسلكيًا"),null,true);
            Tip(message,true);
            Line(I18n.T("افتح «التصحيح اللاسلكي» على الهاتف. إذا كان متصلًا بالفعل فسيظهر في القائمة."),17,Muted,false,14);
            ActionButton(qr?I18n.T("رمز QR جديد"):I18n.T("إعادة البحث"),()=>WirelessPicker(qr),true);
            ActionButton(qr?I18n.T("رمز من ٦ أرقام"):I18n.T("إظهار رمز الإقران"),()=>WirelessPicker(!qr),false);
            ActionButton(I18n.T("مساعدة الاتصال"),()=>WirelessHelp(qr),false);
            ActionButton(I18n.T("رجوع"),WirelessPage,false);
        }
        private void WirelessHelp(bool qr) {
            Page(0,I18n.T("لم يظهر هاتفك؟"),null,true);
            Step(I18n.T("١"),I18n.T("تحقّق من الواي فاي"),I18n.T("استخدم شبكة خاصة واحدة للجهازين."),"wifi",I18n.T("قد تمنع شبكة الضيوف الأجهزة من اكتشاف بعضها."));
            SetupStep(I18n.T("٢"),I18n.T("أظهر خيارات المطوّر"),I18n.T("من «حول الهاتف»"),"code",SetupPage.About,()=>WirelessHelp(qr));
            SetupStep(I18n.T("٣"),qr?I18n.T("افتح ماسح الإقران"):I18n.T("اعرض الأرقام الستة"),
                qr?I18n.T("التصحيح اللاسلكي ثم «إقران جهاز برمز QR»"):I18n.T("التصحيح اللاسلكي ثم «إقران جهاز باستخدام رمز إقران»"),
                qr?"qr":"phone",SetupPage.Wifi,()=>WirelessHelp(qr));
            Step(I18n.T("٤"),I18n.T("لا توجد شبكة مشتركة؟"),I18n.T("جرّب نقطة اتصال ويندوز بكلمة مرور."),"screen",I18n.T("إذا كان الحاسوب يدعم نقطة الاتصال، وصّل الهاتف بها ثم عُد إلى سِتر وأعد المحاولة."));
            Link(I18n.T("إعدادات نقطة اتصال ويندوز"),()=>{
                try { Process.Start(new ProcessStartInfo("ms-settings:network-mobilehotspot"){UseShellExecute=true}); }
                catch(Exception) { Tip(I18n.T("افتح إعدادات ويندوز ثم الشبكة والإنترنت، واختر نقطة اتصال الجوال إن توفرت."),true); }
            });
            Link(I18n.T("إدخال عنوان الهاتف يدويًا"),()=>WirelessAddress("",null));
            footer.Text=I18n.T("إذا منعت الشبكة اكتشاف الأجهزة، استخدم كابل بيانات.");
            ActionButton(I18n.T("إعادة المحاولة"),()=>WirelessPicker(qr),true);
            ActionButton(I18n.T("استخدام الكابل"),Intro,false);
        }
    }
}
