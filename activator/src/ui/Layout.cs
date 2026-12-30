using System;
using System.Diagnostics;
using System.Linq;
using System.Windows;
using System.Windows.Automation;
using System.Windows.Controls;
using System.Windows.Controls.Primitives;
using System.Windows.Input;
using System.Windows.Documents;
using System.Windows.Markup;
using System.Windows.Media;
using System.Windows.Media.Imaging;
using System.Windows.Media.Animation;

namespace Sitr.Activation
{
    internal sealed partial class AssistantWindow : Window
    {
        private const string Ink="#102F32", Green="#00775F", Muted="#4C6468", White="#FFFFFF",
            Paper="#FFFFFF", Mint="#9FF4D2", Soft="#E8F8F2", Pine="#093934", BorderColor="#DFEAE7";
        private static string[] Stages { get { return new string[] { I18n.T("تجهيز الهاتف"), I18n.T("فحص الاتصال"), I18n.T("مراجعة الطلب"), I18n.T("التحقّق من الحماية") }; } }
        private static readonly string[] StageIcons = { "phone", "search", "consent", "shield" };
        private static string[] Numbers { get { return new string[] { I18n.T("١"), I18n.T("٢"), I18n.T("٣"), I18n.T("٤") }; } }
        private readonly Grid shell = Columns(304);
        private readonly StackPanel main = new StackPanel();
        private readonly WrapPanel bottom = new WrapPanel();
        private readonly StackPanel phases = new StackPanel();
        private StackPanel summary;
        private readonly ScrollViewer scroll = new ScrollViewer();
        private readonly TextBlock footer = Txt("",15,Muted,false);
        private readonly Border consentSlot = new Border();
        private readonly TextBlock reviewHint = Txt(I18n.T("مرّر لقراءة تفاصيل الجهاز والتنبيهات قبل الموافقة."),15,"#854510",true);
        private readonly TextBlock stepName = Txt("",15,Green,true);
        private readonly TextBlock header = Txt("",36,Ink,true);
        private readonly StackPanel heading = new StackPanel();
        private readonly Button deviceButton, imageSearchButton;
        private Grid devicePicker;
        private Button phoneChoice, desktopChoice;
        private TextBlock pickerTitle, phoneHint;
        private string phoneDefaultHint;

        // The selector only observes the local USB interface, never an ADB session.
        private void UpdatePhoneHint() {
            if (!devicePicker.IsVisible || !IsActive) return;
            int last=LastPhoneStage();
            bool usb=HasAndroidInterface();
            string text=last>0?I18n.T("متابعة الإعداد")+"  ·  "+Stages[last-1]:
                usb?"USB  ·  "+I18n.T("فحص الهاتف"):phoneDefaultHint;
            if (phoneHint.Text==text)return;
            phoneHint.Text=text;
            phoneHint.Foreground=BrushOf(last>0 || usb?Green:Muted);
            AutomationProperties.SetHelpText(phoneChoice,text);
        }
        private bool phoneCompleted, wirelessScreen;
        private readonly Grid work = Rows(0,1,0);
        private readonly Border rail = PanelBox(Pine,22);
        private readonly Border dock = PanelBox(White,0);
        private readonly ControlTemplate buttonTemplate;
        private Viewbox artwork;
        private Grid brand, compactHead;
        private StackPanel details;
        private int stage, stepIndex;
        private bool compact, shortView;

        private static SolidColorBrush BrushOf(string hex) {
            var b = new SolidColorBrush((Color)ColorConverter.ConvertFromString(hex)); b.Freeze(); return b;
        }
        private static TextBlock Txt(string copy, double size, string color, bool heavy) {
            var t=new TextBlock { FontSize = size, Foreground = BrushOf(color),
                FontWeight = heavy ? FontWeights.Bold : FontWeights.Normal, TextWrapping = TextWrapping.Wrap,
                VerticalAlignment = VerticalAlignment.Center, LineHeight = Math.Ceiling(size * 1.46),
                LineStackingStrategy = LineStackingStrategy.BlockLineHeight };
            // WPF does not consistently honour Unicode isolate markers in mixed RTL device identifiers.
            int a=copy.IndexOf('\u2066'), z=copy.IndexOf('\u2069');
            if(a>=0 && z>a) {
                t.Inlines.Add(new Run(copy.Substring(0,a)));
                t.Inlines.Add(new Run(copy.Substring(a+1,z-a-1)) { FlowDirection=FlowDirection.LeftToRight });
                t.Inlines.Add(new Run(copy.Substring(z+1)));
            } else t.Text=copy;
            return t;
        }
        private static Border PanelBox(string color, int radius) {
            return new Border { Background = BrushOf(color), CornerRadius = new CornerRadius(radius) };
        }
        private static Grid Columns(double first) {
            Grid grid = new Grid();
            grid.ColumnDefinitions.Add(new ColumnDefinition { Width = first == 0 ? GridLength.Auto : new GridLength(first) });
            grid.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
            return grid;
        }
        private static Grid Rows(params int[] heights) {
            var grid = new Grid();
            foreach(int size in heights)
                grid.RowDefinitions.Add(new RowDefinition { Height = size==0 ? GridLength.Auto : new GridLength(size,GridUnitType.Star) });
            return grid;
        }
        private static void At(Grid grid, UIElement child, int col, int row=0) {
            Grid.SetColumn(child,col); Grid.SetRow(child,row); grid.Children.Add(child);
        }
        private static FrameworkElement Vector(double width, double height, string path, string fill, string stroke, double thick, Control tint=null) {
            var shape = new System.Windows.Shapes.Path {
                Fill = fill == null ? null : BrushOf(fill), Stroke = stroke == null ? null : BrushOf(stroke),
                StrokeThickness = thick, StrokeLineJoin = PenLineJoin.Round,
                StrokeStartLineCap = PenLineCap.Round, StrokeEndLineCap = PenLineCap.Round,
                Data = Geometry.Parse(path) };
            if(tint!=null) shape.SetBinding(System.Windows.Shapes.Shape.StrokeProperty,new System.Windows.Data.Binding("Foreground"){Source=tint});
            var c = new Canvas { Width = width, Height = height, FlowDirection = FlowDirection.LeftToRight };
            c.Children.Add(shape); return c;
        }
        private static FrameworkElement Glyph(string key, string color, int size, Control tint=null) {
            string line;
            if(!I18n.Rtl && (key=="next" || key=="back")) key=key=="next"?"back":"next";
            switch (key) {
                case "world": line="M22 12 A10 10 0 1 0 2 12 A10 10 0 1 0 22 12 M2 12 H22 M12 2 C6 7 6 17 12 22 C18 17 18 7 12 2"; break;
                case "search": line="M18 10.5 A7.5 7.5 0 1 1 3 10.5 A7.5 7.5 0 1 1 18 10.5 M16 16 L21.5 21.5";break;
                case "consent": line="M8 5 H6 Q4 5 4 7 V20 Q4 22 6 22 H18 Q20 22 20 20 V7 Q20 5 18 5 H16 M8 3 H16 V7 H8 Z M8 14 L11 17 16 11";break;
                case "download": line="M12 2 V15 M7 10 L12 15 17 10 M3 15 V19 Q3 21 5 21 H19 Q21 21 21 19 V15";break;
                case "file": line="M14 2 H6 Q4 2 4 4 V20 Q4 22 6 22 H18 Q20 22 20 20 V8 L14 2 V8 H20 M8 13 H16 M8 17 H13";break;
                case "qr": line="M3 3 H9 V9 H3 Z M15 3 H21 V9 H15 Z M3 15 H9 V21 H3 Z M14 14 H17 V17 H21 M14 19 V21 H17 M21 21 V21.1 M21 13 V13.1";break;
                case "transfer": line="M3 7 H21 L16 2 M21 17 H3 L8 22";break;
                case "code": line="M7 6 L1.8 12 7 18 M17 6 L22.2 12 17 18 M14 3 L10 21"; break;
                case "toggle": line="M8 5 H16 A7 7 0 0 1 16 19 H8 A7 7 0 0 1 8 5 Z M19 12 A3 3 0 1 1 13 12 A3 3 0 1 1 19 12 Z"; break;
                case "plug": line="M8 8 V2 H16 V8 M11 5 V5.5 M13 5 V5.5 M6 8 H18 V13 Q18 17 14 17 H10 Q6 17 6 13 Z M12 17 V22 M10 19 H14"; break;
                case "shield": line="M12 2 Q17 5 21 5 V11 Q21 18 12 22 Q3 18 3 11 V5 Q7 5 12 2 Z M8 11.5 L11 14.5 16.5 9"; break;
                case "lock": line="M7 10 V7 A5 5 0 0 1 17 7 V10 M6 10 H18 Q20 10 20 12 V19 Q20 21 18 21 H6 Q4 21 4 19 V12 Q4 10 6 10 M12 14 V17"; break;
                case "warning": line="M10 4 Q12 1 14 4 L22 18 Q23 21 20 21 H4 Q1 21 2 18 Z M12 9 V13 M12 17 V17.2"; break;
                case "next": line="M20 12 H4 M11 5 L4 12 11 19"; break;
                case "back": line="M4 12 H20 M13 5 L20 12 13 19"; break;
                case "help": line="M22 12 A10 10 0 1 0 2 12 A10 10 0 1 0 22 12 M9 9 A3 3 0 1 1 13.5 11.6 Q12 12.4 12 14 M12 17 V17.1"; break;
                case "refresh": line="M21 5 V10 H16 M3 19 V14 H8 M4 9 A8.5 8.5 0 0 1 20.6 9 M20 15 A8.5 8.5 0 0 1 3.4 15"; break;
                case "check": line="M4 12 L9.5 17.5 20 6.5"; break;
                case "phone": line="M8 2 H16 Q19 2 19 5 V19 Q19 22 16 22 H8 Q5 22 5 19 V5 Q5 2 8 2 M11 18 H13 M10 5 H14";break;
                case "screen": line="M4 4 H20 Q22 4 22 6 V15 Q22 17 20 17 H4 Q2 17 2 15 V6 Q2 4 4 4 M12 17 V21 M7 21 H17";break;
                case "devices": line="M14 16 H4 Q2 16 2 14 V6 Q2 4 4 4 H18 Q20 4 20 6 V7 M9 16 V20 M5 20 H13 M17 9 H21 Q22 9 22 10 V20 Q22 21 21 21 H17 Q16 21 16 20 V10 Q16 9 17 9 M18.5 18.5 H19.5";break;
                case "wifi": line="M2 8 Q12 -1 22 8 M5 11.5 Q12 5 19 11.5 M8 15 Q12 11 16 15 M11.2 18.5 Q12 17.7 12.8 18.5 L12 19.5 Z";break;
                case "external": line="M13 3 H21 V11 M21 3 L10 14 M9 5 H5 Q3 5 3 7 V19 Q3 21 5 21 H17 Q19 21 19 19 V15"; break;
                default: line="M22 12 A10 10 0 1 0 2 12 A10 10 0 1 0 22 12 M12 11 V16 M12 7 V7.1"; break;
            }
            return new Viewbox { Child=Vector(24,24,line,null,color,key=="check"?2.7:1.85,tint), Width=size, Height=size,
                FlowDirection=FlowDirection.LeftToRight,VerticalAlignment=VerticalAlignment.Center,IsHitTestVisible=false };
        }
        // Keep help local to the control. A native tooltip follows the monitor and
        // text scale, while HelpText exposes the same information to screen readers.
        private static readonly ControlTemplate hintTemplate=(ControlTemplate)XamlReader.Parse(@"
            <ControlTemplate xmlns='http://schemas.microsoft.com/winfx/2006/xaml/presentation' TargetType='ToolTip'>
              <Border CornerRadius='12' Background='#0B3935' Padding='16,11,16,13'>
                <ContentPresenter/>
              </Border>
            </ControlTemplate>");
        private static void Explain(FrameworkElement control,string title,string detail) {
            if(String.IsNullOrWhiteSpace(detail))return;
            var content=new StackPanel {MaxWidth=300,FlowDirection=I18n.Direction};
            if(!String.IsNullOrWhiteSpace(title)) {
                var heading=Txt(title,16,Mint,true);
                heading.Margin=new Thickness(0,0,0,3);
                content.Children.Add(heading);
            }
            content.Children.Add(Txt(detail,16,White,false));
            var tip=new ToolTip { Content=content,Template=hintTemplate,Placement=PlacementMode.Bottom,
                PlacementTarget=control,VerticalOffset=5,FlowDirection=I18n.Direction,
                FontFamily=new FontFamily("Dubai, Segoe UI, Tahoma"),Language=XmlLanguage.GetLanguage(I18n.Tag) };
            control.ToolTip=tip;
            ToolTipService.SetInitialShowDelay(control,280);
            ToolTipService.SetBetweenShowDelay(control,100);
            ToolTipService.SetShowDuration(control,24000);
            // WPF 4.8 uses the target framework's keyboard tooltip defaults.
            // Calling the 4.8.1-only setter prevents the first window from opening.
            AutomationProperties.SetHelpText(control,detail);
            control.Unloaded+=(s,e)=>tip.IsOpen=false;
        }
        private static readonly ControlTemplate hintButtonTemplate=ButtonStyle();
        private static Button HintIcon(string glyph,string title,string detail,int size=34) {
            var button=new Button {Width=size,Height=size,Background=size>=44?BrushOf(Soft):Brushes.Transparent,
                Foreground=BrushOf(Green),Cursor=Cursors.Help,Template=hintButtonTemplate,
                BorderThickness=new Thickness(1),BorderBrush=Brushes.Transparent,Padding=new Thickness(0),
                FocusVisualStyle=null,VerticalAlignment=VerticalAlignment.Center};
            button.Content=Glyph(glyph,Green,size>=44?26:18,button);
            AutomationProperties.SetName(button,I18n.T("شرح ")+title);
            Explain(button,title,detail);
            var tip=(ToolTip)button.ToolTip;
            // Touch, Space and Enter can request the same explanation without hovering.
            button.Click+=(s,e)=>{button.Focus();tip.IsOpen=!tip.IsOpen;};
            button.LostKeyboardFocus+=(s,e)=>tip.IsOpen=false;
            button.MouseLeave+=(s,e)=>tip.IsOpen=false;
            button.IsVisibleChanged+=(s,e)=>{if(!button.IsVisible)tip.IsOpen=false;};
            button.PreviewKeyDown+=(s,e)=>{
                if(e.Key==Key.Escape && tip.IsOpen) { tip.IsOpen=false;e.Handled=true; }
            };
            return button;
        }
        private Image Shield(int size) {
            var mark = new Image { Source=Icon, Width=size, Height=size, Stretch=Stretch.Uniform,
                FlowDirection=FlowDirection.LeftToRight, IsHitTestVisible=false };
            RenderOptions.SetBitmapScalingMode(mark,BitmapScalingMode.HighQuality);
            return mark;
        }
        private void AddDeviceShield(Canvas art) {
            var shield=Shield(118);
            // A light edge keeps the dark parts of the mark distinct from the screens.
            shield.Effect=new System.Windows.Media.Effects.DropShadowEffect {
                Color=BrushOf("#D8FFF0").Color, BlurRadius=5, ShadowDepth=0, Opacity=0.95 };
            ((Canvas)art.FindName("Badge")).Children.Add(shield);
        }
        // Fixed vector coordinates keep the cable and the handset crisp on high-DPI displays.
        private Viewbox PhoneArt() {
            var image=(Canvas)XamlReader.Parse(@"
<Canvas xmlns='http://schemas.microsoft.com/winfx/2006/xaml/presentation'
        xmlns:x='http://schemas.microsoft.com/winfx/2006/xaml' Width='306' Height='257'
        FlowDirection='LeftToRight' IsHitTestVisible='False'>
  <Canvas.Resources>
    <LinearGradientBrush x:Key='case' StartPoint='0,0' EndPoint='0.7,1'>
      <GradientStop Color='#A2E8CF' Offset='0'/><GradientStop Color='#3E9484' Offset='0.21'/>
      <GradientStop Color='#123E3D' Offset='0.62'/><GradientStop Color='#6BB79F' Offset='0.97'/>
    </LinearGradientBrush>
    <LinearGradientBrush x:Key='glass' StartPoint='0.1,0' EndPoint='0.9,1'>
      <GradientStop Color='#59DEC0' Offset='0'/><GradientStop Color='#078773' Offset='0.5'/>
      <GradientStop Color='#074F4A' Offset='1'/>
    </LinearGradientBrush>
    <LinearGradientBrush x:Key='wire' StartPoint='0,0' EndPoint='0,1'>
      <GradientStop Color='#FFE4AE' Offset='0'/><GradientStop Color='#EEAC53' Offset='1'/>
    </LinearGradientBrush>
  </Canvas.Resources>
  <Ellipse Width='256' Height='246' Canvas.Left='26' Canvas.Top='5'>
    <Ellipse.Fill><RadialGradientBrush><GradientStop Offset='0' Color='#8546D9A3'/><GradientStop Offset='1' Color='#0046D9A3'/></RadialGradientBrush></Ellipse.Fill>
  </Ellipse>
  <Ellipse Canvas.Left='37' Canvas.Top='18' Width='223' Height='223' Stroke='#302EF5BE' StrokeDashArray='2 5'/>
  <Ellipse Canvas.Left='54' Canvas.Top='35' Width='189' Height='189' Stroke='#302EF5BE'/>
  <Ellipse Canvas.Left='67' Canvas.Top='48' Width='163' Height='163' Fill='#1617E8B3'/>
  <Path Data='M28 148 C-7 211 235 162 281 97 C302 67 250 65 221 68' Stroke='#544CDBB8' StrokeThickness='1.25'/>
  <Ellipse Width='7' Height='7' Canvas.Left='38' Canvas.Top='89' Fill='#55C8A7'/>
  <Ellipse Width='6' Height='6' Canvas.Left='226' Canvas.Top='33' Fill='#9BFFE0'/>
  <Ellipse Width='5' Height='5' Canvas.Left='273' Canvas.Top='133' Fill='#F4CF90'/>
  <Path Fill='#A5FAD8' Data='M243 49 Q244 60 255 61 Q244 62 243 73 Q242 62 231 61 Q242 60 243 49 M66 169 Q67 175 73 176 Q67 177 66 183 Q65 177 59 176 Q65 175 66 169'/>
  <Path Fill='#FFDA99' Data='M65 36 Q66 48 77 49 Q66 50 65 62 Q64 50 53 49 Q64 48 65 36'/>
  <Canvas x:Name='Lead'>
    <Path Data='M161 189 C171 247 251 251 246 196 L244 177' Stroke='#6003171A' StrokeThickness='7'/>
    <Path Data='M159 187 C169 243 249 247 244 192 L242 174' Stroke='{StaticResource wire}' StrokeThickness='5'/>
  </Canvas>
  <Canvas RenderTransformOrigin='0.5,0.5' Width='306' Height='257'>
    <Canvas.RenderTransform><RotateTransform Angle='-11'/></Canvas.RenderTransform>
    <Rectangle Canvas.Left='103' Canvas.Top='23' Width='106' Height='187' RadiusX='20' RadiusY='20' Fill='#4921413F'/>
    <Rectangle Canvas.Left='99' Canvas.Top='17' Width='106' Height='187' RadiusX='20' RadiusY='20' Fill='{StaticResource case}' Stroke='#58B6A1' StrokeThickness='1'/>
    <Rectangle Canvas.Left='96' Canvas.Top='16' Width='104' Height='186' RadiusX='19' RadiusY='19' Fill='#082829' Stroke='#ACEDDC' StrokeThickness='1.5'/>
    <Rectangle Canvas.Left='101' Canvas.Top='21' Width='94' Height='176' RadiusX='15' RadiusY='15' Fill='{StaticResource glass}'/>
    <Path Data='M101 96 V36 Q101 21 116 21 H178 Q190 21 194 33 C157 36 167 85 101 96Z' Fill='#237BFFDD'/>
    <Path Data='M101 151 C170 137 148 83 195 77 V197 H116 Q101 197 101 182Z' Fill='#1B033634' Clip='M101 21 H195 V182 Q195 197 180 197 H101Z'/>
    <Path Data='M101 168 C148 168 148 104 195 104 M101 178 C147 178 156 118 195 118 M106 190 C152 185 166 132 195 132' Stroke='#4766E7BF'/>
    <Rectangle Canvas.Left='134' Canvas.Top='26' Width='28' Height='7' RadiusX='4' RadiusY='4' Fill='#082829'/>
    <Ellipse Canvas.Left='155' Canvas.Top='28' Width='3' Height='3' Fill='#36746C'/>
    <Path Data='M202 66 V86 M202 93 V103 M94 75 V94' StrokeThickness='2.6' Stroke='#7AD4BB' StrokeStartLineCap='Round' StrokeEndLineCap='Round'/>
    <Path Data='M133 190 H163' StrokeThickness='2.6' Stroke='#8CD8BD' StrokeStartLineCap='Round' StrokeEndLineCap='Round'/>
    <Rectangle x:Name='Connector' Canvas.Left='140' Canvas.Top='201' Width='16' Height='8' RadiusX='2' RadiusY='2' Fill='{StaticResource wire}'/>
  </Canvas>
  <Canvas x:Name='Badge' Canvas.Left='57' Canvas.Top='57'>
    <Canvas.RenderTransform><RotateTransform Angle='8' CenterX='59' CenterY='59'/></Canvas.RenderTransform>
  </Canvas>
  <Canvas x:Name='Plug'>
    <Canvas.RenderTransform><RotateTransform Angle='-8' CenterX='241' CenterY='166'/></Canvas.RenderTransform>
    <Rectangle Canvas.Left='233' Canvas.Top='136' Width='16' Height='17' RadiusX='2' RadiusY='2' Fill='#DEF3EC'/>
    <Path Data='M237 141 V145 M245 141 V145' Stroke='#518677' StrokeThickness='2.8'/>
    <Path Data='M229 151 H253 V169 Q253 176 246 176 H236 Q229 176 229 169Z' Fill='{StaticResource wire}' Stroke='#FFDA9A' StrokeThickness='1.2'/>
    <Path Data='M237 163 H245 M241 159 V167' Stroke='#AC752E' StrokeThickness='1.6' StrokeStartLineCap='Round' StrokeEndLineCap='Round'/>
    <Rectangle Canvas.Left='236' Canvas.Top='175' Width='10' Height='6' Fill='#F2B765' RadiusX='2' RadiusY='2'/>
  </Canvas>
  <Canvas x:Name='Radio' Visibility='Collapsed'>
    <Ellipse Canvas.Left='186' Canvas.Top='137' Width='87' Height='87' Fill='#2318EABA' Stroke='#7250DFC1' StrokeDashArray='3 4'/>
    <Ellipse Canvas.Left='195' Canvas.Top='146' Width='69' Height='69' Fill='#08453F' Stroke='#8BECCD' StrokeThickness='1.6'/>
    <Path Data='M209 175 Q229 157 250 175 M216 182 Q229 169 243 182 M223 189 Q229 183 236 189'
          Stroke='{StaticResource wire}' StrokeThickness='4.3' StrokeStartLineCap='Round' StrokeEndLineCap='Round'/>
    <Ellipse Canvas.Left='226.5' Canvas.Top='193' Width='6' Height='6' Fill='#FFC77F'/>
  </Canvas>
</Canvas>");
            AddDeviceShield(image);
            return new Viewbox { Child=image, Stretch=Stretch.Uniform, MaxWidth=348, MaxHeight=293,
                FlowDirection=FlowDirection.LeftToRight, VerticalAlignment=VerticalAlignment.Center };
        }
        private static readonly Lazy<ImageSource> Wordmark = new Lazy<ImageSource>(() => {
            using(var stream=typeof(AssistantWindow).Assembly.GetManifestResourceStream("Sitr.wordmark")) {
                var source=BitmapFrame.Create(stream, BitmapCreateOptions.PreservePixelFormat, BitmapCacheOption.OnLoad);
                source.Freeze();
                return source;
            }
        });
        private Grid Brand(bool small) {
            var group = Columns(0);
            var mark = PanelBox(small ? Paper : Soft, 13);
            mark.VerticalAlignment=VerticalAlignment.Center;
            mark.Padding=new Thickness(small ? 0 : 4);
            mark.Child=Shield(small ? 38 : 40);
            var label = new StackPanel { Orientation=Orientation.Horizontal,VerticalAlignment=VerticalAlignment.Center };
            var name=new Border {
                Width=small?51:57, Height=small?34:38,
                FlowDirection=FlowDirection.LeftToRight, VerticalAlignment=VerticalAlignment.Center,
                Background=BrushOf(small?Pine:White),
                OpacityMask=new ImageBrush(Wordmark.Value) { Stretch=Stretch.Uniform },
                Margin=I18n.Rtl?new Thickness(0,0,7,0):new Thickness(7,0,0,0)
            };
            RenderOptions.SetBitmapScalingMode(name,BitmapScalingMode.HighQuality);
            AutomationProperties.SetName(name,I18n.T("سِتر"));
            label.Children.Add(name);
            var line=PanelBox(small?BorderColor:"#40736C",0);line.Width=1;line.Height=small?18:24;line.Margin=new Thickness(13,0,13,0);
            label.Children.Add(line);
            label.Children.Add(Txt(I18n.T("مساعد الحماية"),small?16:18,small?Muted:"#CEF3E7",false));
            At(group,mark,0);At(group,label,1);return group;
        }
        // Both choices are single keyboard targets. The illustration is repeated
        // in that device's progress rail so the user can recognise the path.
        private static ControlTemplate DeviceTemplate() {
            return (ControlTemplate)XamlReader.Parse(@"
              <ControlTemplate xmlns='http://schemas.microsoft.com/winfx/2006/xaml/presentation' TargetType='Button'>
                <Border Name='Focus' BorderThickness='2' CornerRadius='25' Padding='3' BorderBrush='Transparent'>
                  <Border Name='Face' Background='White' CornerRadius='20' BorderThickness='1.5' BorderBrush='#C6DFD7'>
                    <ContentPresenter HorizontalAlignment='Stretch' VerticalAlignment='Stretch'/>
                  </Border>
                </Border>
                <ControlTemplate.Triggers>
                  <Trigger Property='IsMouseOver' Value='True'>
                    <Setter TargetName='Face' Property='BorderBrush' Value='#008366'/>
                    <Setter TargetName='Face' Property='Background' Value='#EDFAF4'/>
                  </Trigger>
                  <Trigger Property='IsKeyboardFocused' Value='True'>
                    <Setter TargetName='Focus' Property='BorderBrush' Value='#00775F'/>
                    <Setter TargetName='Face' Property='Background' Value='#EDFAF4'/>
                  </Trigger>
                  <Trigger Property='IsPressed' Value='True'>
                    <Setter TargetName='Face' Property='Background' Value='#D7F4E9'/>
                  </Trigger>
                </ControlTemplate.Triggers>
              </ControlTemplate>");
        }
        private Button DeviceChoice(bool phone,ControlTemplate template,Action select) {
            string title=phone?I18n.T("حماية الهاتف"):I18n.T("حماية الحاسوب");
            string description=phone?I18n.T("تثبيت سِتر أو تحديثه على أندرويد"):I18n.T("تفعيل فلتر سِتر على ويندوز");
            string platform=phone?"Android":"Windows";
            var button=new Button {Template=template,Cursor=Cursors.Hand,FocusVisualStyle=null,
                HorizontalContentAlignment=HorizontalAlignment.Stretch,VerticalContentAlignment=VerticalAlignment.Stretch};
            AutomationProperties.SetName(button,title);
            Explain(button,title,phone?I18n.T("جهّز اتصال الهاتف بالكابل أو الواي فاي، ثم راجع طلب التثبيت أو التحديث."):
                I18n.T("افحص إعدادات ويندوز واختر الحماية التي تريد إضافتها، ثم اختبر الحجب."));
            var layout=Rows(1,0);
            layout.RowDefinitions[1].SharedSizeGroup="DeviceCaptions";
            var illustration=new Grid { ClipToBounds=true };
            var sky=new Border { CornerRadius=new CornerRadius(19,19,0,0),Child=illustration };
            sky.Background=new LinearGradientBrush(BrushOf(phone?"#0D5549":"#0C4B45").Color,
                BrushOf(phone?"#073833":"#082F36").Color,new Point(1,0),new Point(.15,1));
            var art=phone?PhoneArt():ComputerArt();
            art.Margin=new Thickness(18,16,18,6);
            art.HorizontalAlignment=HorizontalAlignment.Center;
            illustration.Children.Add(art);
            var system=Txt(platform,15,"#CEFAE8",true);
            system.FlowDirection=FlowDirection.LeftToRight;
            system.HorizontalAlignment=HorizontalAlignment.Left;
            system.VerticalAlignment=VerticalAlignment.Top;
            system.Margin=new Thickness(19,12,19,0);
            illustration.Children.Add(system);
            At(layout,sky,0);
            var info=Columns(0);
            info.ColumnDefinitions[0].Width=new GridLength(1,GridUnitType.Star);
            info.ColumnDefinitions[1].Width=GridLength.Auto;
            info.Margin=new Thickness(20,15,20,20);
            var labels=new StackPanel { VerticalAlignment=VerticalAlignment.Center };
            labels.Children.Add(Txt(title,26,Ink,true));
            var detail=Txt(description,16,Muted,false);
            labels.Children.Add(detail);
            AutomationProperties.SetAutomationId(button,phone?"Sitr.Phone":"Sitr.Computer");
            if(phone) {
                phoneHint=detail;
                phoneDefaultHint=description;
            } else {
                desktopFilterHint=detail;
                desktopDefaultText=description;
            }
            var arrow=PanelBox(Green,21);
            arrow.Height=arrow.Width=42;
            arrow.Margin=new Thickness(0,0,10,0);
            arrow.Child=Glyph("next",White,22);
            At(info,labels,0);At(info,arrow,1);
            At(layout,info,0,1);
            button.Content=layout;
            button.Click+=delegate {select();};
            return button;
        }
        private Grid BuildPicker() {
            var page=Rows(0,0,1,0);
            page.MaxWidth=1020;page.MaxHeight=735;
            var bar=Columns(0);
            At(bar,Brand(true),0);
            var edition=Txt(I18n.T("نسخة المساعد  ")+typeof(AssistantWindow).Assembly.GetName().Version.ToString(3),15,Muted,false);
            var controls=new StackPanel { Orientation=Orientation.Horizontal,HorizontalAlignment=HorizontalAlignment.Right };
            controls.Children.Add(edition);
            Button updates=null;
            updates=Btn(I18n.T("التحقّق من التحديثات"),()=>CheckPublishedAssistant(updates),2);
            updates.FontSize=14;
            updates.ToolTip="mslamdeep.github.io/Sitr/";
            controls.Children.Add(updates);
            languageButton=LanguageButton();
            controls.Children.Add(languageButton);
            At(bar,controls,1);
            bar.SizeChanged+=(s,e)=>edition.Visibility=e.NewSize.Width<925?Visibility.Collapsed:Visibility.Visible;
            At(page,bar,0);
            pickerTitle=Txt(I18n.T("أيّ جهاز تريد حمايته؟"),40,Ink,true);
            pickerTitle.TextAlignment=TextAlignment.Center;
            pickerTitle.Focusable=true;
            KeyboardNavigation.SetIsTabStop(pickerTitle,false);
            At(page,pickerTitle,0,1);
            var choices=Columns(0);
            Grid.SetIsSharedSizeScope(choices,true);
            choices.ColumnDefinitions[0].Width=new GridLength(1,GridUnitType.Star);
            var template=DeviceTemplate();
            phoneChoice=DeviceChoice(true,template,Intro);
            desktopChoice=DeviceChoice(false,template,OpenPc);
            At(choices,phoneChoice,0);
            At(choices,desktopChoice,1);
            At(page,choices,0,2);
            var note=Columns(28);
            note.HorizontalAlignment=HorizontalAlignment.Center;
            At(note,Glyph("lock",Green,17),0);
            At(note,Txt(I18n.T("ستراجع الإعدادات وتوافق عليها قبل التثبيت."),16,Muted,false),1);
            At(page,note,0,3);
            page.SizeChanged+=(s,e)=>{
                bool small=e.NewSize.Height<520 || e.NewSize.Width<760;
                bar.Margin=new Thickness(0,small?0:8,0,0);
                pickerTitle.FontSize=small?31:41;
                pickerTitle.LineHeight=small?44:59;
                pickerTitle.Margin=small?new Thickness(0,9,0,7):new Thickness(0,27,0,23);
                note.Margin=new Thickness(0,small?10:20,0,small?0:10);
                phoneChoice.Margin=desktopChoice.Margin=new Thickness(small?2:6,0,small?2:6,0);
            };
            return page;
        }
        private void ChooseDevice() {
            if(working || ending)return;
            StopWatching();StopFollowUp();
            ResumeTools=null;
            if(ReleaseWifi(ChooseDevice))return;
            bridge=null;autoSelect=false;
            // Discard the previous page including consent, wireless fields and search text.
            main.Children.Clear();bottom.Children.Clear();
            consentSlot.Child=null;summary=null;footer.Text="";
            shell.Visibility=Visibility.Collapsed;
            devicePicker.Visibility=Visibility.Visible;
            if(IsActive)pickerTitle.Focus();
        }
        private void BuildSide() {
            var panel=Rows(0,1,0,0);
            brand=Brand(false);
            brand.HorizontalAlignment=HorizontalAlignment.Center;
            At(panel,new Viewbox {Child=brand,StretchDirection=StretchDirection.DownOnly,
                Stretch=Stretch.Uniform,Margin=new Thickness(16,0,16,0)},0,0);
            artwork=PhoneArt();
            At(panel,artwork,0,1);
            desktopArt=ComputerArt();
            desktopArt.Visibility=Visibility.Collapsed;
            At(panel,desktopArt,0,1);
            phases.HorizontalAlignment=HorizontalAlignment.Center;
            phases.Width=238;
            At(panel,phases,0,2);
            details=new StackPanel();
            var line=PanelBox("#416B66",0); line.Height=1; line.Margin=new Thickness(28,11,28,15);
            details.Children.Add(line);
            var note=Columns(31);
            At(note,Glyph("lock","#88DABD",18),0);
            var label=railProgress;
            At(note,label,1);
            note.HorizontalAlignment=HorizontalAlignment.Center;
            details.Children.Add(note);
            At(panel,details,0,3);
            rail.Child=panel;
            rail.Background=new LinearGradientBrush(
                new GradientStopCollection {
                    new GradientStop((Color)ColorConverter.ConvertFromString("#0C4941"),0),
                    new GradientStop((Color)ColorConverter.ConvertFromString("#093B38"),0.55),
                    new GradientStop((Color)ColorConverter.ConvertFromString("#082E30"),1) },
                new Point(1,0),new Point(0.1,1));
        }
        private void Phase(int active) {
            stage=active;
            if(pcPage){PcRail();return;}
            railProgress.Text=phoneCompleted?I18n.T("اكتمل الإعداد"):Remaining(active);
            stepName.Text=phoneCompleted?I18n.T("اكتمل إعداد الهاتف"):I18n.T("الهاتف   •   ")+Stages[active]+"   "+Numbers[active]+I18n.T("/٤");
            AutomationProperties.SetName(stepName,stepName.Text);
            DrawProgress(Stages,StageIcons,active,phoneCompleted);
        }
        private void PhoneComplete(bool complete) {
            if(phoneCompleted==complete || pcPage || stage!=3)return;
            phoneCompleted=complete;
            Phase(stage);
        }
        private void DrawProgress(string[] names,string[] icons,int active,bool complete) {
            if(pcPage)deviceButton.Visibility=Visibility.Collapsed;
            phases.Children.Clear();
            for(int n=0;n<names.Length;n++) {
                bool here=!complete && n==active, done=complete || n<active;
                var g=Columns(54);
                g.Height=shortView?45:57;
                if(n>0) {
                    var top=PanelBox(n<=active?"#65A894":"#4A7C72",0);
                    top.Width=1.5;top.Height=g.Height/2-14;top.VerticalAlignment=VerticalAlignment.Top;
                    At(g,top,0);
                }
                if(n<names.Length-1) {
                    var tail=PanelBox(done?"#65A894":"#4A7C72",0);
                    tail.Width=1.5;tail.Height=g.Height/2-14;tail.VerticalAlignment=VerticalAlignment.Bottom;
                    At(g,tail,0);
                }
                if(here) {
                    var ring=PanelBox("#1C6557",21);ring.Width=ring.Height=42;
                    At(g,ring,0);
                }
                var dot=PanelBox(here?Mint:done?"#256C5C":"#0C403D",16);
                dot.Width=dot.Height=32;
                if(!here && !done) { dot.BorderBrush=BrushOf("#709E93"); dot.BorderThickness=new Thickness(1); }
                dot.Child=Glyph(done?"check":icons[n],here?Pine:done?Mint:"#CAEBDF",18);
                At(g,dot,0);
                var text=Txt(names[n]+(here?"  ·  "+Numbers[n]+"/"+Numbers[names.Length-1]:""),17,here?White:"#BDDBD4",here);
                if(shortView)text.LineHeight=22;
                Explain(dot,names[n],pcPage?PcStageHelp[n]:PhoneStageHelp[n]);
                text.Margin=new Thickness(7,0,0,0);At(g,text,1);
                AutomationProperties.SetName(text, names[n]+(here?I18n.T("، المرحلة الحالية"):done?I18n.T("، تمت مراجعتها"):""));
                phases.Children.Add(g);
            }
        }
        private static string[] PhoneStageHelp { get { return new string[] {
            I18n.T("اختر الكابل أو الاتصال اللاسلكي واتبع الخطوات على الهاتف."),
            I18n.T("نحدّد الهاتف ونراجع إصدار سِتر وصلاحية إدارة الجهاز."),
            I18n.T("تحقّق من هوية الهاتف والإجراء المطلوب قبل الموافقة."),
            I18n.T("أكمل الحماية على الهاتف وتحقّق من النتيجة قبل فصل الاتصال.")
        }; } }
        private static string[] PcStageHelp { get { return new string[] {
            I18n.T("نعرض حالة الحجب الحالية في ويندوز والمتصفّحات."),
            I18n.T("اختر ما تريد إضافته وراجع أثر الإعدادات قبل التثبيت."),
            I18n.T("اختبر حجب المواقع والبحث الآمن، ثم جرّب متصفّحك.")
        }; } }
        // Reflow the rail into the heading on smaller desktops instead of shrinking text.
        private void Fit(double width,double height) {
            compact=width<936 || height<525;
            shortView=height<650;
            bool tiny=width<790 || height<560;
            double inset=width>=1080?44:width<860?22:32;
            shell.ColumnDefinitions[0].Width=new GridLength(compact?0:width>=1060?324:290);
            rail.Visibility=compact?Visibility.Collapsed:Visibility.Visible;
            rail.Margin=new Thickness(12,12,0,12);
            rail.Padding=new Thickness(0,shortView?12:24,0,shortView?14:25);
            artwork.Visibility=pcPage || height<536?Visibility.Collapsed:Visibility.Visible;
            details.Visibility=height<558?Visibility.Collapsed:Visibility.Visible;
            heading.Margin=new Thickness(0,tiny?7:shortView?12:33,0,0);
            header.FontSize=tiny?27:shortView?30:36;
            header.LineHeight=Math.Ceiling(header.FontSize*1.35);
            header.Margin=new Thickness(0,compact?4:0,0,shortView?2:5);
            work.Margin=new Thickness(inset,0,inset,shortView?12:22);
            dock.Padding=new Thickness(0,shortView?6:11,0,0);
            main.Margin=new Thickness(0,0,5,6);
            if(fitInvitation!=null)fitInvitation(height);
            ArrangeSteps(height);
            ArrangeSummary(height);
            ArrangeConsent(height);
            Phase(stage);
        }

        private static ControlTemplate ConsentStyle() {
            return (ControlTemplate)XamlReader.Parse(@"
              <ControlTemplate xmlns='http://schemas.microsoft.com/winfx/2006/xaml/presentation' TargetType='CheckBox'>
                <Border Name='Frame' Padding='10,11' Background='#F7FAF9' BorderThickness='1.5' BorderBrush='#D8E5E1' CornerRadius='12'>
                  <Grid>
                    <Grid.ColumnDefinitions><ColumnDefinition Width='32'/><ColumnDefinition Width='*'/></Grid.ColumnDefinitions>
                    <Border Name='Box' Width='22' Height='22' CornerRadius='6' Background='White' BorderBrush='#738B85'
                            BorderThickness='1.5' VerticalAlignment='Center'>
                      <Path Name='Mark' FlowDirection='LeftToRight' Stroke='White' StrokeStartLineCap='Round'
                            StrokeEndLineCap='Round' StrokeLineJoin='Round' StrokeThickness='2.4'
                            Data='M3 10 L7.5 14.5 16 5.5' Visibility='Collapsed'/>
                    </Border>
                    <ContentPresenter Grid.Column='1' Margin='6,0,4,0' VerticalAlignment='Center'/>
                  </Grid>
                </Border>
                <ControlTemplate.Triggers>
                  <Trigger Property='IsMouseOver' Value='True'><Setter TargetName='Frame' Property='BorderBrush' Value='#84B7A4'/></Trigger>
                  <Trigger Property='IsChecked' Value='True'>
                    <Setter TargetName='Frame' Property='Background' Value='#E9F9F2'/>
                    <Setter TargetName='Box' Property='Background' Value='#00775F'/>
                    <Setter TargetName='Box' Property='BorderBrush' Value='#00775F'/>
                    <Setter TargetName='Mark' Property='Visibility' Value='Visible'/>
                  </Trigger>
                  <Trigger Property='IsKeyboardFocused' Value='True'><Setter TargetName='Frame' Property='BorderBrush' Value='#006E58'/></Trigger>
                </ControlTemplate.Triggers>
              </ControlTemplate>");
        }
        private static ControlTemplate ButtonStyle() {
            return (ControlTemplate)XamlReader.Parse(@"
              <ControlTemplate xmlns='http://schemas.microsoft.com/winfx/2006/xaml/presentation' TargetType='Button'>
                <Border Name='Focus' BorderThickness='2' CornerRadius='14' BorderBrush='Transparent' Padding='1'>
                  <Border Name='Face' Background='{TemplateBinding Background}' BorderThickness='{TemplateBinding BorderThickness}'
                          BorderBrush='{TemplateBinding BorderBrush}' Padding='{TemplateBinding Padding}' CornerRadius='11'>
                    <ContentPresenter HorizontalAlignment='Center' VerticalAlignment='Center'/>
                  </Border>
                </Border>
                <ControlTemplate.Triggers>
                  <Trigger Property='IsMouseOver' Value='True'>
                    <Setter TargetName='Face' Property='Background' Value='#E9F6F1'/>
                    <Setter TargetName='Face' Property='BorderBrush' Value='#89C3AF'/>
                  </Trigger>
                  <MultiTrigger><MultiTrigger.Conditions><Condition Property='Tag' Value='primary'/><Condition Property='IsMouseOver' Value='True'/></MultiTrigger.Conditions>
                    <Setter TargetName='Face' Property='Background' Value='#005C49'/>
                    <Setter TargetName='Face' Property='BorderBrush' Value='#005C49'/>
                  </MultiTrigger>
                  <Trigger Property='IsPressed' Value='True'><Setter TargetName='Face' Property='Opacity' Value='0.83'/></Trigger>
                  <Trigger Property='IsKeyboardFocused' Value='True'><Setter TargetName='Focus' Property='BorderBrush' Value='#15715F'/></Trigger>
                  <Trigger Property='IsEnabled' Value='False'>
                    <Setter TargetName='Face' Property='Background' Value='#E7EEEC'/>
                    <Setter TargetName='Face' Property='BorderBrush' Value='#D4DFDB'/>
                  </Trigger>
                </ControlTemplate.Triggers>
              </ControlTemplate>");
        }
        internal AssistantWindow():this(false) {}
        internal AssistantWindow(bool desktop) {
            Title=I18n.T("سِتر   |   حماية الهاتف والحاسوب");
            using (var stream = typeof(AssistantWindow).Assembly.GetManifestResourceStream("Sitr.icon")) {
                if (stream != null) {
                    var icon = new System.Windows.Media.Imaging.IconBitmapDecoder(stream,
                        System.Windows.Media.Imaging.BitmapCreateOptions.PreservePixelFormat,
                        System.Windows.Media.Imaging.BitmapCacheOption.OnLoad);
                    Icon = icon.Frames.OrderByDescending(frame => frame.PixelWidth).First();
                }
            }
            FontFamily=new FontFamily("Dubai, Segoe UI, Tahoma");
            Language=XmlLanguage.GetLanguage(I18n.Tag);
            WindowStartupLocation=WindowStartupLocation.CenterScreen;
            FlowDirection=I18n.Direction;
            var room=SystemParameters.WorkArea;
            Width=room.Width>16?Math.Min(1100,room.Width-16):900;
            Height=room.Height>16?Math.Min(734,room.Height-16):640;
            MinWidth=Math.Min(700,Width);MinHeight=Math.Min(500,Height);
            UseLayoutRounding=true; Background=BrushOf(Paper);
            TextOptions.SetTextFormattingMode(this,TextFormattingMode.Ideal);
            buttonTemplate=ButtonStyle();
            shell.Background=Brushes.Transparent;
            BuildSide();At(shell,rail,0);
            work.MaxWidth=804;
            compactHead=Columns(0); At(compactHead,Brand(true),0);
            stepName.HorizontalAlignment=HorizontalAlignment.Right;At(compactHead,stepName,1);
            heading.Children.Add(compactHead);
            AutomationProperties.SetLiveSetting(header,AutomationLiveSetting.Polite);
            header.Focusable=true;KeyboardNavigation.SetIsTabStop(header,false);
            var top=Columns(0);
            top.ColumnDefinitions[0].Width=new GridLength(1,GridUnitType.Star);
            top.ColumnDefinitions[1].Width=GridLength.Auto;
            deviceButton=Btn(I18n.T("اختيار الجهاز"),ChooseDevice,1);
            imageSearchButton=Btn(I18n.T("بحث الصور عبر سِتر"),PcSearch,1);
            imageSearchButton.Visibility=Visibility.Collapsed;
            At(top,header,0);
            foreach(var button in new[]{deviceButton,imageSearchButton}) {
                button.MinHeight=43;button.Padding=new Thickness(13,4,13,4);
                button.VerticalAlignment=VerticalAlignment.Center;
                button.HorizontalAlignment=HorizontalAlignment.Right;
                button.Margin=new Thickness(10,0,0,0);
                At(top,button,1);
            }
            heading.Children.Add(top);
            At(work,heading,0,0);
            scroll.VerticalScrollBarVisibility=ScrollBarVisibility.Auto;
            scroll.HorizontalScrollBarVisibility=ScrollBarVisibility.Disabled;
            scroll.Focusable=false;
            scroll.Content=main;At(work,scroll,0,1);
            scroll.ScrollChanged+=(s,e)=>UpdateReviewHint();
            var foot=new StackPanel();
            footer.Margin=new Thickness(0,0,0,3);
            reviewHint.Margin=new Thickness(0,0,0,4);
            reviewHint.Visibility=Visibility.Collapsed;
            AutomationProperties.SetLiveSetting(reviewHint,AutomationLiveSetting.Polite);
            foot.Children.Add(reviewHint);
            foot.Children.Add(consentSlot);
            foot.Children.Add(footer);
            foot.Children.Add(bottom);
            dock.BorderBrush=BrushOf(BorderColor);dock.BorderThickness=new Thickness(0,1,0,0);
            dock.Child=foot;At(work,dock,0,2);
            At(shell,work,1);
            var canvas=PanelBox(Paper,22);
            var surface=new Grid();
            surface.Children.Add(shell);
            devicePicker=BuildPicker();
            var hints=new System.Windows.Threading.DispatcherTimer { Interval=TimeSpan.FromSeconds(3) };
            hints.Tick+=(s,e)=>UpdatePhoneHint();
            Action updatePicker=()=>{
                bool visible=devicePicker.IsVisible && IsActive && !ending;
                hints.IsEnabled=visible;
                if(!visible)return;
                UpdatePhoneHint();
                RefreshDesktopFilterHint();
            };
            devicePicker.IsVisibleChanged+=(s,e)=>updatePicker();
            Activated+=(s,e)=>updatePicker();
            Deactivated+=(s,e)=>hints.Stop();
            Closed+=(s,e)=>hints.Stop();
            surface.Children.Add(devicePicker);
            surface.SizeChanged+=(s,e)=>{
                bool small=e.NewSize.Width<820 || e.NewSize.Height<550;
                devicePicker.Margin=small?new Thickness(22,15,22,16):new Thickness(54,22,54,25);
            };
            canvas.Child=surface;canvas.MaxWidth=1220;canvas.MaxHeight=808;
            Background=BrushOf("#EFF5F3");Content=canvas;
            PreviewKeyDown+=ScrollGuide;
            Fit(Width-16,Height-39);
            shell.SizeChanged+=(s,e)=>Fit(e.NewSize.Width,e.NewSize.Height);
            Closing+=(s,e)=>{ if(working){e.Cancel=true;footer.Text=I18n.T("انتظر انتهاء العملية قبل إغلاق النافذة.");} };
            Closing+=FinishWindow;
            // A shortcut may suggest a device, but only a selection starts discovery.
            ChooseDevice();
            if(desktop)Loaded+=(s,e)=>{if(devicePicker.IsVisible)desktopChoice.Focus();};
        }
        private void ScrollGuide(object sender,KeyEventArgs e) {
            if(devicePicker.IsVisible || e.OriginalSource is TextBox || e.OriginalSource is PasswordBox)return;
            if(Keyboard.Modifiers!=ModifierKeys.None || scroll.ScrollableHeight<=0) return;
            switch(e.Key) {
                case Key.PageDown: scroll.PageDown(); break;
                case Key.PageUp: scroll.PageUp(); break;
                case Key.Home: scroll.ScrollToTop(); break;
                case Key.End: scroll.ScrollToBottom(); break;
                default: return;
            }
            e.Handled=true;
        }
        private void Page(int step,string title,string sub,bool wifi=false) {
            StopWatching();
            StopFollowUp();
            var illustration=(Canvas)artwork.Child;
            wirelessScreen=wifi || WirelessActive;
            foreach(string layer in new[]{"Lead","Connector","Plug","Radio"})
                ((UIElement)illustration.FindName(layer)).Visibility=wirelessScreen==(layer=="Radio")?Visibility.Visible:Visibility.Collapsed;
            devicePicker.Visibility=Visibility.Collapsed;
            shell.Visibility=Visibility.Visible;
            deviceButton.Visibility=working?Visibility.Collapsed:Visibility.Visible;
            phoneCompleted=false;
            imageSearchButton.Visibility=Visibility.Collapsed;
            if(pcPage) {
                pcPage=false;
                desktopArt.Visibility=Visibility.Collapsed;
                artwork.Visibility=shell.ActualHeight<536?Visibility.Collapsed:Visibility.Visible;
            }
            Phase(step);stepIndex=0;summary=null;
            consentSlot.Child=null;
            ArrangeConsent(shell.ActualHeight>0?shell.ActualHeight:Height-39);
            header.Text=title;footer.Text="";
            main.Children.Clear();bottom.Children.Clear();scroll.ScrollToHome();
            if(IsActive) header.Focus();
            if(!String.IsNullOrEmpty(sub)) Line(sub,18,Muted,false,0);
            if(IsVisible && SystemParameters.ClientAreaAnimation && !working) {
                var offset=new TranslateTransform();
                main.RenderTransform=offset;
                offset.BeginAnimation(TranslateTransform.YProperty,new DoubleAnimation(6,0,TimeSpan.FromMilliseconds(175)) {
                    EasingFunction=new ExponentialEase { EasingMode=EasingMode.EaseOut, Exponent=5 },
                    FillBehavior=FillBehavior.Stop });
            }
        }
        private TextBlock Line(string message,int size,string color,bool bold,int gap) {
            var t=Txt(message,size,color,bold);t.Margin=new Thickness(0,gap,0,0);main.Children.Add(t);return t;
        }
        private TextBlock Tip(string message,bool warning,string icon=null) {
            var note=PanelBox(warning?"#FFF4E1":Soft,12);
            note.Margin=new Thickness(0,14,0,0);note.Padding=new Thickness(12,12,15,12);
            var g=Columns(34);
            At(g,Glyph(icon??(warning?"warning":"info"),warning?"#94510E":Green,21),0);
            var text=Txt(message,17,warning?"#734312":"#145747",false);
            text.Margin=new Thickness(5,0,0,0);At(g,text,1);
            note.Child=g;main.Children.Add(note);
            return text;
        }
        private StackPanel Step(string n,string title,string description,string icon,string hint=null) {
            bool first=stepIndex++==0;
            var g=Columns(54);g.Tag=first?"first":"item";
            g.Margin=new Thickness(0,first?18:14,0,0);
            if(!first) {
                var rule=PanelBox(BorderColor,0);
                rule.Height=1;rule.Tag="separator";rule.Margin=new Thickness(66,14,0,0);
                main.Children.Add(rule);
            }
            FrameworkElement marker;
            if(!String.IsNullOrWhiteSpace(hint))marker=HintIcon(icon,title,hint,54);
            else {
                var tile=PanelBox(Soft,12);
                tile.Width=tile.Height=48;
                tile.Child=Glyph(icon,Green,26);
                marker=tile;
            }
            marker.VerticalAlignment=VerticalAlignment.Top;
            marker.Margin=new Thickness(0,3,0,0);
            At(g,marker,0);
            var content=new StackPanel { Margin=new Thickness(13,0,0,0) };
            var name=Txt("",21,Ink,true);
            name.Inlines.Add(new Run(n+".  "){Foreground=BrushOf(Green)});
            name.Inlines.Add(new Run(title));
            AutomationProperties.SetName(name,n+"، "+title);
            content.Children.Add(name);
            var t=Txt(description,18,Muted,false);
            if(description.Length==0)t.Visibility=Visibility.Collapsed;
            content.Children.Add(t);
            At(g,content,1);main.Children.Add(g);
            ArrangeSteps(shell.ActualHeight>0?shell.ActualHeight:Height-39);
            return content;
        }
        private void ArrangeSteps(double height) {
            // Keep the essential steps visible on short laptop screens, preserving a scroll path.
            double gap=height<560?6:height<660?12:height<718?17:22;
            if(main.Children.OfType<Grid>().Any(g=>Equals(g.Tag,"first") && ((StackPanel)g.Children[1]).Children.Count>2))
                gap=height<610?4:height<720?8:13;
            foreach(FrameworkElement item in main.Children) {
                string tag=item.Tag as string;
                if(tag=="separator") {
                    item.Margin=new Thickness(item.Margin.Left,gap,0,0);
                } else if(tag=="item" || tag=="first") {
                    item.Margin=new Thickness(0,tag=="first"?gap+6:gap,0,0);
                    var content=(StackPanel)((Grid)item).Children[1];
                    var title=(TextBlock)content.Children[0];
                    var copy=(TextBlock)content.Children[1];
                    title.FontSize=height<610?19:21;
                    title.LineHeight=height<610?26:31;
                    copy.FontSize=height<670?17:18;
                    copy.LineHeight=height<610?23:height<670?25:27;
                }
            }
        }
        private void BeginSummary(Inspection report) {
            var frame=PanelBox("#F7FAF9",15);
            frame.Margin=new Thickness(0,11,0,0);
            frame.Padding=new Thickness(18,2,18,3);
            summary=new StackPanel();
            var device=Columns(WirelessActive?50:36);
            if(WirelessActive) {
                var icon=WifiAvatar("phone");icon.Width=icon.Height=40;
                At(device,icon,0);
            } else At(device,Glyph(report.Device.Virtual?"screen":"phone",Green,22),0);
            var desc=Txt(Identity(report),17,Ink,true);
            desc.Margin=new Thickness(5,0,0,0);
            At(device,desc,1);
            summary.Children.Add(device);
            frame.Child=summary;
            main.Children.Add(frame);
        }
        private void ArrangeSummary(double height) {
            if(summary==null) return;
            bool brief=summary.Children.Count<=7;
            double padding=height<550?1:height<610?3:height<670?6:height<720?9:11;
            if(brief && height>=660) padding+=4;
            if(pcPage || stage==3)padding=height<600?1:4;
            foreach(FrameworkElement child in summary.Children) {
                var row=child as Grid;
                if(row!=null) row.Margin=new Thickness(0,padding,0,padding);
            }
        }
        // Keep the actual CheckBox ahead of the action buttons in keyboard and reading order.
        // Resizing changes only geometry. It must never grant consent or recreate the control.
        private void PlaceConsent(CheckBox agree) {
            agree.Margin=new Thickness(0,0,0,4);
            AutomationProperties.SetHelpText(agree,I18n.T("راجع تفاصيل الجهاز والتنبيهات أعلاه قبل الموافقة."));
            consentSlot.Child=agree;
            ArrangeConsent(shell.ActualHeight>0?shell.ActualHeight:Height-39);
        }
        private void ArrangeConsent(double height) {
            bool review=consentSlot.Child!=null;
            compactHead.Visibility=compact && !(review && height<540)?Visibility.Visible:Visibility.Collapsed;
            footer.Visibility=review && height<610?Visibility.Collapsed:Visibility.Visible;
            UpdateReviewHint();
        }
        private void UpdateReviewHint() {
            bool more=consentSlot.Child!=null && scroll.ScrollableHeight>1;
            reviewHint.Text=scroll.VerticalOffset+1>=scroll.ScrollableHeight?I18n.T("راجع البيانات واختر الموافقة إذا كان الجهاز صحيحًا."):I18n.T("مرّر لمراجعة بقية التفاصيل قبل الموافقة.");
            reviewHint.Visibility=more?Visibility.Visible:Visibility.Collapsed;
        }
        private void Row(string key,string value,bool good,bool pending=false,string hint=null,string icon="info") {
            var line=PanelBox(BorderColor,0);line.Height=1;summary.Children.Add(line);
            var g=Columns(163);
            At(g,Txt(key,16,Muted,false),0);
            var status=Columns(26);
            var color=pending?Muted:good?Green:"#894609";
            At(status,Glyph(!pending && good?"check":"info",color,18),0);
            var text=Txt(value,17,color,true);
            text.Margin=new Thickness(5,0,0,0);At(status,text,1);
            At(g,status,1);
            if(!String.IsNullOrWhiteSpace(hint)) {
                status.Background=Brushes.Transparent;
                Explain(status,key,hint);
                g.ColumnDefinitions.Add(new ColumnDefinition { Width=GridLength.Auto });
                At(g,HintIcon(icon,key,hint),2);
            }
            summary.Children.Add(g);
        }
        private Button Btn(string text,Action action,int kind) {
            bool primary=kind==0, link=kind==2;
            var b=new Button {
                Template=buttonTemplate,Tag=primary?"primary":link?"link":"secondary",
                Cursor=Cursors.Hand,MinHeight=link?39:54,FocusVisualStyle=null,
                Padding=new Thickness(link?7:17,link?2:8,link?7:17,link?2:8),
                Background=BrushOf(primary?Green:White), Foreground=BrushOf(primary?White:Green),
                BorderBrush=BrushOf(primary?Green:"#BCD3CC"), BorderThickness=new Thickness(link?0:1),
                Margin=new Thickness(0,2,link?0:6,0) };
            AutomationProperties.SetName(b,text);
            string glyph = text==I18n.T("اختيار الجهاز")?"devices":text==I18n.T("الاتصال لاسلكيًا")?"wifi":text==I18n.T("بحث الصور عبر سِتر")?"search":text==I18n.T("إعادة بناء الحماية")?"shield":text.Contains(I18n.T("مساعدة"))?"help":
                text==I18n.T("خيارات المطوّر")?"code":text==DesktopText.UpdateSites || text==I18n.T("التحقّق من التحديثات") || text==I18n.T("تحديث فلتر الكلمات") || text.Contains(I18n.T("إعادة"))?"refresh":
                text.Contains(I18n.T("رجوع")) || text.Contains(I18n.T("البداية")) || text.Contains(I18n.T("العودة"))?"back":text.Contains("Google")||text.Contains(I18n.T("تعريفات"))?"external":
                text.Contains("Andoff")?"transfer":text.Contains("QR") || text==I18n.T("إظهار رمز الإقران")?"qr":
                text==I18n.T("رمز من ٦ أرقام")?"code":text==I18n.T("هاتفي مقترن")?"phone":text==I18n.T("اختيار الملف")?"file":
                text==I18n.T("إنهاء")?"check":primary || link?"next":"";
            var content = new DockPanel();
            var label=Txt(text,link?16:17,Green,true);
            if(glyph.Length>0) {
                var symbol=Glyph(glyph,primary?White:Green,link?16:19,b);
                bool leading=glyph!="next" && glyph!="external";
                symbol.Margin=leading?new Thickness(0,0,9,0):new Thickness(9,0,0,0);
                DockPanel.SetDock(symbol,leading?Dock.Left:Dock.Right);
                content.Children.Add(symbol);
            }
            content.Children.Add(label);
            b.Content=content;
            label.SetBinding(TextBlock.ForegroundProperty,new System.Windows.Data.Binding("Foreground"){Source=b});
            b.IsEnabledChanged+=(s,e)=>b.Foreground=BrushOf(!b.IsEnabled?"#526661":Equals(b.Tag,"primary")?White:Green);
            b.Click+=(s,e)=>{ if(!working) action(); };
            return b;
        }
        private Button ActionButton(string label,Action click,bool primary) {
            var b=Btn(label,click,primary?0:1);bottom.Children.Add(b);return b;
        }
        private static void PrimaryAction(Button button,bool primary) {
            string style=primary?"primary":"secondary";
            if(Equals(button.Tag,style)) return;
            button.Tag=style;
            button.Background=BrushOf(primary?Green:White);
            button.BorderBrush=BrushOf(primary?Green:"#BCD3CC");
            button.Foreground=BrushOf(!button.IsEnabled?"#526661":primary?White:Green);
        }
        private void Link(string label,Action click) {
            var b=Btn(label,click,2);b.HorizontalAlignment=HorizontalAlignment.Left;
            b.Margin=new Thickness(0,7,0,0);main.Children.Add(b);
        }
        private void Browse(string url) {
            try { Process.Start(new ProcessStartInfo(url){UseShellExecute=true}); }
            catch { Tip(I18n.T("تعذّر فتح المتصفح. تحقق من إعداد المتصفح الافتراضي في ويندوز."),true); }
        }
    }
}

