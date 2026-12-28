using System;
using System.Collections.Generic;
using System.IO;
using System.IO.Compression;
using System.Net;
using System.Text;
using System.Text.RegularExpressions;
using System.Windows;
using System.Windows.Automation;
using System.Windows.Controls;
using Microsoft.Win32;

namespace Sitr.Activation
{
    // The signed APK is the single source of UI translations for both clients.
    // Never translate an identifier, user value, search term or device response.
    internal static class I18n
    {
        internal static readonly string[] Tags={"ar","en","es","fr","pt-BR","de","tr","id","hi","ur","zh-Hans"};
        internal static readonly string[] Names={"العربية","English","Español","Français","Português (Brasil)","Deutsch","Türkçe","Bahasa Indonesia","हिन्दी","اردو","简体中文"};
        private const string Preferences=@"HKEY_CURRENT_USER\Software\Sitr\Interface";
        private static Dictionary<string,string> terms=new Dictionary<string,string>(StringComparer.Ordinal);
        internal static string Tag {get;private set;}
        internal static bool Rtl {get{return Tag=="ar" || Tag=="ur";}}
        internal static FlowDirection Direction {get{return Rtl?FlowDirection.RightToLeft:FlowDirection.LeftToRight;}}

        static I18n() {
            Tag="ar";
            try { Select(Registry.GetValue(Preferences,"Language","ar") as string,false); }
            catch (Exception) { /* Keep the original interface if preferences are unavailable. */ }
        }
        private static string ReadRow(string row,int id) {
            if(row==null || !row.StartsWith(id.ToString(System.Globalization.CultureInfo.InvariantCulture)+"\t",StringComparison.Ordinal))
                throw new InvalidDataException();
            var text=row.Substring(row.IndexOf('\t')+1);
            if(String.IsNullOrWhiteSpace(text) || text.IndexOf('\t')>=0)throw new InvalidDataException();
            return text.Replace(@"\n","\n").Replace(@"\u2066","\u2066").Replace(@"\u2068","\u2068").Replace(@"\u2069","\u2069");
        }
        private static StreamReader Open(ZipArchive zip,string code) {
            var file=zip.GetEntry("assets/i18n/"+code+".tsv");
            if(file==null || file.Length>1048576)throw new InvalidDataException();
            return new StreamReader(file.Open(),new UTF8Encoding(false,true));
        }
        internal static bool Select(string tag,bool save) {
            if(Array.IndexOf(Tags,tag)<0)return false;
            if(Tag==tag)return true;
            try {
                var next=new Dictionary<string,string>(StringComparer.Ordinal);
                if(tag!="ar") {
                    using(var data=typeof(I18n).Assembly.GetManifestResourceStream("Sitr.apk"))
                    using(var archive=new ZipArchive(data,ZipArchiveMode.Read))
                    using(var keys=Open(archive,"ar"))
                    using(var values=Open(archive,tag.Split('-')[0])) {
                        for(int i=1;!keys.EndOfStream;i++) {
                            string original=ReadRow(keys.ReadLine(),i);
                            string translated=ReadRow(values.ReadLine(),i);
                            if(original.EndsWith("\u2066",StringComparison.Ordinal) && !translated.EndsWith("\u2066",StringComparison.Ordinal))
                                translated+=" \u2066";
                            if(original.StartsWith(":\u2069",StringComparison.Ordinal) && translated.StartsWith(":",StringComparison.Ordinal)
                                && translated.IndexOf('\u2069')<0) translated=translated.Insert(1,"\u2069");
                            next.Add(original,translated);
                        }
                        if(next.Count==0 || !values.EndOfStream)return false;
                    }
                }
                if(save) Registry.SetValue(Preferences,"Language",tag,RegistryValueKind.String);
                terms=next;
                Tag=tag;
                return true;
            } catch (Exception) {return false;}
        }
        internal static string T(string original) {
            if(Tag=="ar" || String.IsNullOrEmpty(original))return original;
            string key=original.Trim(), translated;
            if(!terms.TryGetValue(key,out translated))return original;
            if(original.Length==key.Length)return translated;
            int start=original.IndexOf(key,StringComparison.Ordinal);
            return original.Substring(0,start)+translated+original.Substring(start+key.Length);
        }
        internal static bool KnownMessage(string message) {
            if(String.IsNullOrEmpty(message))return false;
            return Tag=="ar" ? message[0]>='\u0600' && message[0]<='\u06ff' : terms.ContainsValue(message);
        }

        // Substitute only signed static gallery labels. Never interpolate a search query.
        internal static string Gallery(string content,bool html) {
            if(html)content=content.Replace("على الهاتف","على الحاسوب").Replace("lang=\"ar\" dir=\"rtl\"",
                "lang=\""+Tag+"\" dir=\""+(Rtl?"rtl":"ltr")+"\"");
            if(Tag=="ar")return content;
            return Regex.Replace(content,html?"(?<=>)[^<\\r\\n]+(?=<)|(?<=aria-label=\")[^\"]+(?=\")":"(?<=\")[^\"\\r\\n]*[ء-ي][^\"\\r\\n]*(?=\")",match=>{
                string value=T(match.Value);
                if(value==match.Value)return value;
                return html?WebUtility.HtmlEncode(value):value.Replace("\\","\\\\").Replace("\"","\\\"").Replace("\n","\\n");
            });
        }
    }

    internal sealed partial class AssistantWindow
    {
        private Button LanguageButton() {
            var button=Btn(I18n.Names[Array.IndexOf(I18n.Tags,I18n.Tag)],ShowLanguages,1);
            button.MinHeight=40;
            button.Padding=new Thickness(10,3,10,3);
            button.Margin=new Thickness(10,0,0,0);
            var content=new StackPanel {Orientation=Orientation.Horizontal};
            content.Children.Add(Glyph("world",Green,19,button));
            var name=Txt(I18n.Names[Array.IndexOf(I18n.Tags,I18n.Tag)],16,Green,true);
            name.Margin=new Thickness(8,0,0,0);
            content.Children.Add(name);
            button.Content=content;
            AutomationProperties.SetName(button,I18n.T("لغة المساعد")+" · "+name.Text);
            Explain(button,I18n.T("لغة المساعد"),name.Text);
            return button;
        }

        private void ShowLanguages() {
            var menu=new ContextMenu {FlowDirection=I18n.Direction,FontFamily=FontFamily,FontSize=16};
            for(int i=0;i<I18n.Tags.Length;i++) {
                string tag=I18n.Tags[i];
                var item=new MenuItem {Header=I18n.Names[i],IsChecked=tag==I18n.Tag,
                    Padding=new Thickness(8,5,12,5),MinWidth=176};
                item.Click+=(s,e)=>{
                    if(tag==I18n.Tag || working || ending || !devicePicker.IsVisible)return;
                    if(!I18n.Select(tag,true)) {
                        MessageBox.Show(this,I18n.T("لم نتمكّن من قراءة الإعدادات. راجع أذونات ويندوز وأعد المحاولة."),I18n.T("لغة المساعد"));
                        return;
                    }
                    var next=new AssistantWindow {WindowStartupLocation=WindowStartupLocation.Manual,
                        Left=Left,Top=Top,Width=Width,Height=Height,WindowState=WindowState};
                    Application.Current.MainWindow=next;
                    next.Show();
                    Close();
                };
                menu.Items.Add(item);
            }
            menu.PlacementTarget=languageButton;
            menu.Placement=System.Windows.Controls.Primitives.PlacementMode.Bottom;
            menu.IsOpen=true;
        }
        private Button languageButton;
    }
}
