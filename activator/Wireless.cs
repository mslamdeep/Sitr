using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using System.Runtime.InteropServices;
using System.Security;
using System.Text.RegularExpressions;
using System.Threading;
using System.Windows;
using System.Windows.Automation;
using System.Windows.Controls;
using System.Windows.Input;

namespace Sitr.Activation
{
    // A single observation from adb's local mDNS cache. A pairing port is short-lived.
    internal sealed class WifiPeer
    {
        internal string Address,Id,Port,PairingId;
        internal Target Connected;
    }

    // One user-selected Wi-Fi endpoint per session. No discovery loop over IPs, no legacy tcpip.
    internal sealed class WirelessSession
    {
        private const string Service = "._adb-tls-connect._tcp";
        private const string GuidPattern = @"adb-[A-Za-z0-9_.-]{1,112}";
        private const string QrPattern = @"\Astudio-[A-Za-z0-9]{10}\z";
        internal sealed class QrConflict : InvalidOperationException
        {
            internal QrConflict() : base(I18n.T("ظهر أكثر من عنوان لرمز الإقران. اعرض رمزًا جديدًا وامسحه بهاتف واحد.")) { }
        }
        private static string Changed { get { return I18n.T("تغيّرت معلومات الإقران. اختر هاتفك من جديد أو امسح رمزًا جديدًا."); } }
        private static string Retry { get { return I18n.T("تعذّر مطابقة الاتصال مع الهاتف الذي اخترته. أوقف التصحيح اللاسلكي ثم أعد الإقران، أو استخدم الكابل."); } }
        private static string NoService { get { return I18n.T("لم نتعرّف على عنوان الاتصال الآمن. راجع العنوان وتأكد أن الشبكة تسمح باكتشاف الأجهزة، أو استخدم الكابل."); } }
        private static string Busy { get { return I18n.T("الهاتف متصل من قبل. إذا أنهيت عملك السابق، اختر هذا الكمبيوتر ثم «نسيان» على الهاتف وأعد المحاولة."); } }
        private readonly Func<string,int,Action<StreamWriter>,Reply> execute;
        private readonly List<Target> opened = new List<Target>();
        private readonly HashSet<string> replaced = new HashSet<string>(StringComparer.Ordinal);
        private readonly object gate=new object();
        private Target chosen;
        private bool closing;
        internal bool PendingCleanup { get { lock(gate) return closing && opened.Count!=0; } }

        internal WirelessSession(Func<string,int,Action<StreamWriter>,Reply> command) { execute=command; }

        private static char Digit(char c) {
            if (c>='\u0660' && c<='\u0669') return (char)('0'+c-'\u0660');
            if (c>='\u06f0' && c<='\u06f9') return (char)('0'+c-'\u06f0');
            return c;
        }
        private static string Normalize(string input) {
            return new string((input??"").Trim(' ').Select(Digit).ToArray());
        }
        private static bool Port(string value) {
            int port;
            return Regex.IsMatch(value,@"\A[1-9][0-9]{3,4}\z") && Int32.TryParse(value,out port)
                && port>=1024 && port<=65535 && port!=5555;
        }
        internal static string Address(string input) {
            string address=Normalize(input);
            if (!Regex.IsMatch(address,@"\A(?:[0-9]{1,3}\.){3}[0-9]{1,3}:[1-9][0-9]{3,4}\z")) return null;
            string[] parts=address.Split('.',':');
            if(!Port(parts[4])) return null;
            for(int i=0;i<4;i++)
                if((parts[i].Length>1 && parts[i][0]=='0') || Int32.Parse(parts[i])>255) return null;
            int b=Int32.Parse(parts[1]);
            if(parts[0]!="10" && !(parts[0]=="172" && b>=16 && b<=31) && !(parts[0]=="192" && b==168)) return null;
            return address;
        }
        internal static string PairAddress(string address,string port) {
            string clean=Normalize(port);
            if (String.IsNullOrEmpty(address) || address!=Address(address) || !Port(clean)) return null;
            string pairing=address.Substring(0,address.IndexOf(':')+1)+clean;
            return pairing==address ? null : pairing;
        }

        // PasswordBox.SecurePassword is disposed by the caller. Never construct a managed
        // string from the code. Use plain ASCII plus LF on stdin, independent of console locale.
        internal static bool Code(SecureString secret, StreamWriter input) {
            return WriteSecret(secret,input,false);
        }
        private static bool WriteSecret(SecureString secret, StreamWriter input,bool qr) {
            int length=qr?16:6;
            if(secret==null || secret.Length!=length) return false;
            IntPtr buffer=Marshal.SecureStringToGlobalAllocUnicode(secret);
            byte[] bytes=new byte[length+1];
            try {
                for(int i=0;i<length;i++) {
                    char c=(char)Marshal.ReadInt16(buffer,i*2);
                    if(!qr)c=Digit(c);
                    if(!(c>='0' && c<='9') && !(qr && (c>='a' && c<='z' || c>='A' && c<='Z')))return false;
                    bytes[i]=(byte)c;
                }
                bytes[length]=10;
                if(input!=null) {
                    input.BaseStream.Write(bytes,0,bytes.Length);
                    input.BaseStream.Flush();
                }
                return true;
            } finally {
                Array.Clear(bytes,0,bytes.Length);
                Marshal.ZeroFreeGlobalAllocUnicode(buffer);
            }
        }

        // Read only a TLS record already in adb's local cache. No probing nearby hosts.
        // Refuse conflicting names or addresses even if one line appears to match.
        internal static string ServiceId(string cache,string endpoint) {
            string id=null;
            var entries=new List<Match>();
            foreach(string line in cache.Split('\n')) {
                var m=Regex.Match(line.Trim(),@"\A(\S+)[ \t]+_adb-tls-connect\._tcp\.?[ \t]+(\S+)\z");
                if(!m.Success) continue;
                entries.Add(m);
                if(m.Groups[2].Value!=endpoint) continue;
                if(id!=null && id!=m.Groups[1].Value) throw new InvalidOperationException(Retry);
                id=m.Groups[1].Value;
            }
            if(id==null) return null;
            if(!Regex.IsMatch(id,@"\A"+GuidPattern+@"\z") ||
                entries.Any(m=>m.Groups[1].Value==id && m.Groups[2].Value!=endpoint))
                throw new InvalidOperationException(Retry);
            return id;
        }
        private string Cache(string endpoint) {
            var reply=execute("mdns services",5000,null);
            return reply.Ok ? ServiceId(reply.Text,endpoint) : null;
        }
        private string Devices() {
            var reply=execute("devices -l",6000,null);
            if(!reply.Ok || !reply.Text.Contains("List of devices attached")) throw new InvalidOperationException(Retry);
            return reply.Text;
        }
        private static Target FindAlias(string list,string id) {
            var shortName=Find(list,id+Service);
            var fullName=Find(list,id+Service+".");
            if(shortName!=null && fullName!=null)throw new InvalidOperationException(Retry);
            return shortName??fullName;
        }
        private static bool CodeName(string id,string name) {
            // Some Android versions use a different six-character suffix per service.
            if(name==id)return true;
            var stem=Regex.Match(id,@"\A(adb-[A-Za-z0-9_.-]+-)[A-Za-z0-9]{6}\z");
            return stem.Success && Regex.IsMatch(name,@"\A"+Regex.Escape(stem.Groups[1].Value)+@"[A-Za-z0-9]{6}\z");
        }
        // The cache contains other users' devices too. Only surface an existing, ready
        // TLS connection or a single matching pairing announcement on the same host.
        // Reading these two lists never sends a shell command to a discovered phone.
        internal List<WifiPeer> Nearby(string qrName) {
            if(qrName!=null && !Regex.IsMatch(qrName,QrPattern))throw new InvalidOperationException(Changed);
            string list=Devices();
            var cache=execute("mdns services",5000,null);
            if(!cache.Ok)throw new InvalidOperationException(NoService);
            var records=cache.Text.Split('\n')
                .Select(line=>Regex.Match(line.Trim(),@"\A(\S+)[ \t]+_adb-tls-(connect|pairing)\._tcp\.?[ \t]+(\S+)\z"))
                .Where(m=>m.Success)
                .Select(m=>new {Name=m.Groups[1].Value,Pair=m.Groups[2].Value=="pairing",
                    Endpoint=m.Groups[3].Value,Host=m.Groups[3].Value.Split(':')[0]})
                .Distinct().ToList();
            var byName=records.ToLookup(r=>new { r.Pair,r.Name });
            if(qrName!=null && byName[new { Pair=true,Name=qrName }].Count()>1)throw new QrConflict();
            var peers=new List<WifiPeer>();
            foreach(var host in records.GroupBy(r=>r.Host)) {
                var connections=host.Where(r=>!r.Pair).ToArray();
                if(connections.Length!=1)continue;
                var c=connections[0];
                if(c.Endpoint!=Address(c.Endpoint) || !Regex.IsMatch(c.Name,@"\A"+GuidPattern+@"\z") ||
                    byName[new { c.Pair,c.Name }].Count()!=1)continue;
                Target direct,alias;
                try {
                    direct=Find(list,c.Endpoint);
                    alias=FindAlias(list,c.Name);
                } catch(InvalidOperationException) { continue; } // Conflicting or incomplete device row.
                var connected=direct??alias;
                if(connected!=null) {
                    if(connected.Ready && (direct==null || alias==null))
                        peers.Add(new WifiPeer{Address=c.Endpoint,Id=c.Name,Connected=connected});
                    continue;
                }
                var offers=host.Where(r=>r.Pair).ToArray();
                if(offers.Length!=1)continue;
                var offer=offers[0];
                if((qrName!=null?offer.Name!=qrName:!CodeName(c.Name,offer.Name)) ||
                    byName[new { offer.Pair,offer.Name }].Count()!=1 ||
                    offer.Endpoint==c.Endpoint || offer.Endpoint!=Address(offer.Endpoint))continue;
                peers.Add(new WifiPeer{Address=c.Endpoint,Id=c.Name,PairingId=offer.Name,
                    Port=offer.Endpoint.Split(':')[1]});
            }
            return peers;
        }
        internal static Target Find(string list,string serial) {
            string[] lines=list.Split('\n');
            string[] matches=lines.Where(line=>Regex.IsMatch(line.Trim(),@"\A"+Regex.Escape(serial)+@"[ \t]")).ToArray();
            if(matches.Length==0) return null;
            if(matches.Length!=1) throw new InvalidOperationException(Retry);
            string details=matches[0].Trim().Substring(serial.Length);
            // Reuse the USB parser's model, state and transport rules without teaching
            // general USB discovery to accept unselected wireless devices.
            var parsed=Target.Parse("wireless"+details);
            if(parsed.Count!=1 || parsed[0].Transport.Length==0 ||
                Regex.Matches(details,@"\btransport_id:").Count!=1 ||
                lines.Count(l=>Regex.IsMatch(l,@"(?:\A|\s)transport_id:"+parsed[0].Transport+@"(?:\s|\z)"))!=1)
                throw new InvalidOperationException(Retry);
            parsed[0].Serial=serial;
            return parsed[0];
        }
        // Remember an observed replacement even if adb later recycles its transport ID.
        private bool Replaced(Target expected,Target seen) {
            if(expected.Transport!=seen.Transport ||
                (expected.Model.Length!=0 && seen.Model.Length!=0 && seen.Model!=expected.Model))
                replaced.Add(expected.Serial);
            return replaced.Contains(expected.Serial);
        }
        private void Track(Target phone) {
            if(phone==null) return;
            var previous=opened.FirstOrDefault(t=>t.Serial==phone.Serial);
            if(previous==null) opened.Add(phone);
            else if(Replaced(previous,phone)) throw new InvalidOperationException(Retry);
            else if(previous.Model.Length==0 && phone.Model.Length>0) previous.Model=phone.Model;
        }
        internal List<Target> Current(string list) {
            lock(gate) {
                var selected=chosen;
                if(closing || selected==null) throw new InvalidOperationException(Retry);
                var target=Find(list,selected.Serial);
                if(target==null || Replaced(selected,target) || !selected.Same(target))
                    throw new InvalidOperationException(Retry);
                return new List<Target>{target};
            }
        }

        // The first devices call may start adb. Give its cache time to populate before
        // displaying the short-lived pairing dialog, then recheck before submitting.
        internal string CheckEndpoint(string endpoint) {
            if(String.IsNullOrEmpty(endpoint) || endpoint!=Address(endpoint)) throw new InvalidOperationException(NoService);
            Devices();
            for(int i=0;i<5;i++) {
                if(i>0) Thread.Sleep(550);
                string id=Cache(endpoint);
                if(id==null) continue;
                var list=Devices();
                if(Find(list,endpoint)!=null || FindAlias(list,id)!=null) throw new InvalidOperationException(Busy);
                return id;
            }
            throw new InvalidOperationException(NoService);
        }
        internal Target Connect(string endpoint,string port,SecureString code,string expectedId) {
            lock(gate) {
                if(closing || chosen!=null) throw new InvalidOperationException(Retry);
                if(PairAddress(endpoint,port)==null || !Code(code,null))throw new InvalidOperationException(Retry);
                string before=Devices();
                string id=Cache(endpoint);
                if(id==null) throw new InvalidOperationException(NoService);
                if(id!=expectedId) throw new InvalidOperationException(Retry);
                if(Find(before,endpoint)!=null || FindAlias(before,id)!=null)throw new InvalidOperationException(Busy);
                return Establish(endpoint,port,code,id,false);
            }
        }
        internal Target Pair(WifiPeer selected,string qrName,SecureString secret) {
            lock(gate) {
                bool qr=qrName!=null;
                if(closing || chosen!=null || selected==null || selected.Connected!=null ||
                    !WriteSecret(secret,null,qr))throw new InvalidOperationException(Changed);
                // Re-read both services after the user's click. A refreshed port, device
                // identifier or switched method requires a new choice, never a retry.
                var match=Nearby(qrName).FirstOrDefault(p=>p.Connected==null && p.Id==selected.Id &&
                    p.Address==selected.Address && p.Port==selected.Port && p.PairingId==selected.PairingId);
                if(match==null)throw new InvalidOperationException(Changed);
                return Establish(match.Address,match.Port,secret,match.Id,qr);
            }
        }
        internal Target Select(WifiPeer selected) {
            lock(gate) {
                if(closing || chosen!=null || selected==null || selected.Connected==null)
                    throw new InvalidOperationException(Retry);
                var match=Nearby(null).FirstOrDefault(p=>p.Id==selected.Id && p.Address==selected.Address &&
                    selected.Connected.Same(p.Connected));
                if(match==null)throw new InvalidOperationException(Retry);
                // This transport predates us. Do not add it to 'opened' or disconnect
                // it on exit, even if identity verification or the later scan fails.
                return Verify(match.Connected,match.Address,match.Id);
            }
        }
        private Target Verify(Target phone,string endpoint,string id) {
            var identity=execute("-t "+phone.Transport+" get-serialno",6000,null);
            if(!identity.Ok || identity.Text!=phone.Serial || Cache(endpoint)!=id)
                throw new InvalidOperationException(Retry);
            chosen=phone;
            return Current(Devices()).Single();
        }
        private Target Establish(string endpoint,string port,SecureString code,string id,bool qr) {
            string pair=PairAddress(endpoint,port);
            if(pair==null)throw new InvalidOperationException(Retry);
            var result=execute("pair "+pair,28000,input=>{
                if(!WriteSecret(code,input,qr)) throw new InvalidOperationException(Retry);
            });
            var answer=Regex.Match(result.Text,@"\A(?:Enter pairing code:\s*)?Successfully paired to "+
                Regex.Escape(pair)+@" \[guid=("+GuidPattern+@")\]\z");
            if(!result.Ok || !answer.Success)
                throw new InvalidOperationException(qr?I18n.T("لم يتأكّد الإقران. امسح رمز QR جديدًا على الهاتف."):
                    I18n.T("لم يتأكّد الإقران. افتح نافذة الإقران على الهاتف واستخدم الرمز الجديد."));
            if(id!=answer.Groups[1].Value) throw new InvalidOperationException(Retry);
            bool manual=false;
            try {
                // Recent platform-tools connect by service name asynchronously. Give
                // that transport time to appear before considering a second connection.
                string list;
                for(int i=0;i<5;i++) {
                    if(i>0) Thread.Sleep(300);
                    list=Devices();
                    Track(FindAlias(list,id));
                    if(Find(list,endpoint)!=null) throw new InvalidOperationException(Busy);
                    if(opened.Count!=0) break;
                }
                if(Cache(endpoint)!=id) throw new InvalidOperationException(Retry);
                if(opened.Count==0) {
                    list=Devices();
                    Track(FindAlias(list,id));
                    if(Find(list,endpoint)!=null) throw new InvalidOperationException(Busy);
                }
                if(opened.Count==0) {
                    Reply connected=execute("connect "+endpoint,13000,null);
                    if(!connected.Ok || connected.Text!="connected to "+endpoint) throw new InvalidOperationException(Retry);
                    manual=true;
                }
                for(int attempt=0;attempt<6;attempt++) {
                    list=Devices();
                    var auto=FindAlias(list,id);
                    var direct=manual?Find(list,endpoint):null;
                    Track(auto); Track(direct);
                    var phone=direct??auto;
                    if(phone!=null && phone.Ready)return Verify(phone,endpoint,id);
                    if(attempt<5) Thread.Sleep(360);
                }
                throw new InvalidOperationException(Retry);
            } catch {
                Disconnect();
                throw;
            }
        }
        private bool Gone(Target phone) {
            var now=Find(Devices(),phone.Serial);
            if(now==null) return true;
            Replaced(phone,now);
            return false;
        }
        private bool CloseTarget(Target phone) {
            if(Gone(phone))return true;
            if(replaced.Contains(phone.Serial))return false;
            // A successful reply can precede removal from "devices -l". Recheck
            // membership without issuing a second disconnect from the same click.
            var done=execute("disconnect "+phone.Serial,4500,null);
            int attempts=done.Ok && done.Text=="disconnected "+phone.Serial?4:1;
            for(int i=0;i<attempts;i++) {
                if(i>0) Thread.Sleep(170);
                if(Gone(phone))return true;
                if(replaced.Contains(phone.Serial))break;
            }
            return false;
        }
        internal bool Disconnect() {
            lock(gate) {
                chosen=null;
                closing=true;
                for(int i=opened.Count-1;i>=0;i--) {
                    try {
                        if(CloseTarget(opened[i]))opened.RemoveAt(i);
                    } catch(Exception) { /* Retain only unconfirmed targets for a manual retry. */ }
                }
                return opened.Count==0;
            }
        }
        internal static bool Release(ref WirelessSession slot) {
            var active=Volatile.Read(ref slot);
            if(active==null)return true;
            if(!active.Disconnect())return false;
            var prior=Interlocked.CompareExchange(ref slot,null,active);
            return prior==active || prior==null;
        }
    }

    internal sealed partial class Bridge
    {
        private WirelessSession wireless;
        internal bool HasWireless { get { return Volatile.Read(ref wireless)!=null; } }
        internal string CheckWireless(string endpoint) { return new WirelessSession(Run).CheckEndpoint(endpoint); }
        internal List<WifiPeer> Nearby(string qrName) { return new WirelessSession(Run).Nearby(qrName); }
        internal Target PairQr(WifiPeer peer,string name,SecureString password) {
            if(name==null)throw new InvalidOperationException(I18n.T("امسح رمز QR جديدًا."));
            return StartWireless(s=>s.Pair(peer,name,password));
        }
        internal Target PairCode(WifiPeer peer,SecureString code) {
            return StartWireless(s=>s.Pair(peer,null,code));
        }
        internal Target SelectWifi(WifiPeer peer) { return StartWireless(s=>s.Select(peer)); }
        internal Target PairPhone(string endpoint,string port,SecureString code,string expectedId) {
            return StartWireless(s=>s.Connect(endpoint,port,code,expectedId));
        }
        private Target StartWireless(Func<WirelessSession,Target> start) {
            var session=new WirelessSession(Run);
            if(Interlocked.CompareExchange(ref wireless,session,null)!=null)
                throw new InvalidOperationException(I18n.T("أغلق الاتصال السابق أولًا."));
            try { return start(session); }
            catch {
                if(!session.PendingCleanup) Interlocked.CompareExchange(ref wireless,null,session);
                throw;
            }
        }
        private List<Target> WithWirelessTargets(string output,List<Target> local) {
            var active=Volatile.Read(ref wireless);
            return active==null?local:active.Current(output);
        }
        internal bool ClosePairing() {
            return WirelessSession.Release(ref wireless);
        }
    }

    internal sealed partial class AssistantWindow
    {
        private bool WirelessActive {
            get { var api=bridge as Bridge; return api!=null && api.HasWireless; }
        }
        private bool EndWireless() {
            var api=bridge as Bridge;
            return api==null || api.ClosePairing();
        }

        private void WirelessPage() {
            if(ReleaseWifi(WirelessPage)) return;
            ResumeTools=null;
            Page(0,I18n.T("جهّز الاتصال اللاسلكي"),null,true);
            ConnectionOptions(true);
            Line(I18n.T("أندرويد ١١ فأحدث  •  وصّل الجهازين بنفس شبكة الواي فاي الخاصة."),17,Muted,false,0);
            SetupStep(I18n.T("١"),I18n.T("اضغط «رقم الإصدار» ٧ مرات"),I18n.T("مكانه في «حول الهاتف»"),"code",SetupPage.About,WirelessPage);
            SetupStep(I18n.T("٢"),I18n.T("فعّل التصحيح اللاسلكي"),I18n.T("مكانه في «خيارات المطوّر»"),"wifi",SetupPage.Wifi,WirelessPage);
            Step(I18n.T("٣"),I18n.T("اضغط اسم «التصحيح اللاسلكي»"),I18n.T("اختر الإقران برمز QR أو بالأرقام."),"qr",
                I18n.T("اختر نفس الطريقة هنا وعلى هاتفك. للإقران بالأرقام، أبقِ نافذة الأرقام الستة مفتوحة على الهاتف."));
            footer.Text=I18n.T("استخدم ماسح التصحيح اللاسلكي. الكاميرا العادية لا تدعم الإقران.");
            ActionButton(I18n.T("إظهار رمز الإقران"),()=>PrepareWireless(()=>WirelessPicker(true)),true);
            ActionButton(I18n.T("رمز من ٦ أرقام"),()=>PrepareWireless(()=>WirelessPicker(false)),false);
            ActionButton(I18n.T("هاتفي مقترن"),()=>PrepareWireless(()=>WirelessPicker(false,true)),false);
        }
        private void PrepareWireless(Action showPhones) {
            Action retry=()=>PrepareWireless(showPhones);
            ResumeTools=null;
            var path=toolsPath;
            Run(0,I18n.T("نجهّز الاتصال اللاسلكي"),()=>path!=null && GoogleTools.Trusted(path)?path:GoogleTools.Find(),found=>{
                if(found==null) { ResumeTools=retry; Tools(null); return; }
                toolsPath=found;
                showPhones();
            },message=>{ ResumeTools=retry; Tools(message); });
        }
        private void WirelessField(Control field,string label) {
            Line(label,17,Ink,true,14);
            field.FlowDirection=FlowDirection.LeftToRight;
            field.Foreground=BrushOf(Ink);
            field.Background=System.Windows.Media.Brushes.Transparent;
            field.BorderThickness=new Thickness(0);
            field.FontSize=21;
            field.Height=44;
            field.Padding=new Thickness(10,0,10,0);
            field.VerticalContentAlignment=VerticalAlignment.Center;
            field.HorizontalContentAlignment=HorizontalAlignment.Left;
            AutomationProperties.SetName(field,label);
            var box=PanelBox(White,10);
            box.Margin=new Thickness(0,4,0,0);
            box.BorderThickness=new Thickness(2);
            box.BorderBrush=BrushOf("#7C9792");
            box.Child=field;
            field.GotKeyboardFocus+=(s,e)=>box.BorderBrush=BrushOf(Green);
            field.LostKeyboardFocus+=(s,e)=>box.BorderBrush=BrushOf("#7C9792");
            main.Children.Add(box);
        }
        private TextBlock WirelessMessage() {
            var note=Line("",16,"#854510",true,8);
            note.Visibility=Visibility.Collapsed;
            AutomationProperties.SetLiveSetting(note,AutomationLiveSetting.Assertive);
            return note;
        }
        private static void AlertField(TextBlock note,Control field,string message) {
            note.Text=message;
            note.Visibility=Visibility.Visible;
            field.Focus();
            note.BringIntoView();
        }
        private void WirelessExample(string host) {
            bool portOnly=host!=null;
            var sample=new StackPanel { Orientation=Orientation.Horizontal, FlowDirection=FlowDirection.LeftToRight,
                HorizontalAlignment=HorizontalAlignment.Right,Margin=new Thickness(0,5,0,0),IsHitTestVisible=false };
            if(portOnly) sample.Children.Add(Txt(host+":",16,Muted,false));
            sample.Children.Add(Txt(portOnly?"37125":"192.168.1.8:39123",16,Green,true));
            var arrow=Glyph("next",Green,19);
            arrow.Margin=new Thickness(5,0,6,0);
            sample.Children.Add(arrow);
            sample.Children.Add(Txt(portOnly?I18n.T("مثال على المنفذ"):I18n.T("مثال على العنوان الكامل"),16,Muted,false));
            main.Children.Add(sample);
        }
        private void WirelessAddress(string previous,string error) {
            Page(0,I18n.T("الإقران اليدوي"),I18n.T("أدخل العنوان إذا أردت تحديد هاتف بعينه. يلزم أن تسمح الشبكة باكتشاف الأجهزة."),true);
            SetupStep(I18n.T("١"),I18n.T("افتح «التصحيح اللاسلكي»"),I18n.T("مكانه في «خيارات المطوّر»"),"toggle",SetupPage.Wifi,()=>WirelessAddress(previous,null));
            var address=new TextBox {MaxLength=32, Text=previous, IsUndoEnabled=false};
            WirelessField(address,I18n.T("اكتب «عنوان IP والمنفذ» من هذه الصفحة"));
            WirelessExample(null);
            var warning=WirelessMessage();
            if(!String.IsNullOrEmpty(error)) AlertField(warning,address,error);
            footer.Text=I18n.T("استخدم كمبيوتر تثق به. يسمح التصحيح بالوصول إلى الهاتف.");
            ActionButton(I18n.T("متابعة"),delegate {
                string destination=WirelessSession.Address(address.Text);
                if(destination==null) {
                    AlertField(warning,address,I18n.T("أدخل عنوان الشبكة الخاصة كاملًا مع المنفذ كما في المثال، أو استخدم الكابل."));return;
                }
                var api=new Bridge(toolsPath);
                Run(0,I18n.T("نتحقّق من عنوان الهاتف"),()=>api.CheckWireless(destination),
                    id=>WirelessPairing(destination,id,null),message=>WirelessAddress(destination,message));
            },true).IsDefault=true;
            ActionButton(I18n.T("رجوع"),()=>WirelessPicker(false),false);
        }

        private void WirelessPairing(string address,string id,string error) {
            Page(0,I18n.T("إقران هذا الكمبيوتر"),null,true);
            if(!String.IsNullOrEmpty(error)) Tip(error,true);
            Step(I18n.T("٢"),I18n.T("اضغط «إقران الجهاز باستخدام رمز الاقتران»"),I18n.T("اترك النافذة مفتوحة. اكتب الأرقام بعد \u2066")+
                address.Split(':')[0]+I18n.T(":\u2069 ثم رمز الاقتران."),"phone");
            var port=new TextBox {MaxLength=8,IsUndoEnabled=false};
            WirelessField(port,I18n.T("منفذ الإقران"));
            WirelessExample(address.Split(':')[0]);
            var code=new PasswordBox { MaxLength=12 };
            WirelessField(code,I18n.T("رمز الاقتران المكوّن من ٦ أرقام"));
            var warning=WirelessMessage();
            footer.Text=I18n.T("عند الانتهاء اختر هذا الكمبيوتر ثم «نسيان» وأوقف التصحيح اللاسلكي.");
            ActionButton(I18n.T("إقران وفحص الهاتف"),delegate {
                string value=port.Text;
                if(WirelessSession.PairAddress(address,value)==null) {
                    AlertField(warning,port,I18n.T("اكتب منفذ الإقران الجديد وحده من نافذة الرمز. يختلف عن منفذ الاتصال."));return;
                }
                var password=code.SecurePassword;
                code.Clear();
                if(!WirelessSession.Code(password,null)) {
                    password.Dispose();
                    AlertField(warning,code,I18n.T("اكتب رمز الاقتران المؤقت المكوّن من ٦ أرقام من الهاتف."));return;
                }
                var api=new Bridge(toolsPath);
                Run(1,I18n.T("نطابق الهاتف ونتحقّق من الإذن"),delegate {
                    using(password) return NamedPhone(api,api.PairPhone(address,value,password,id));
                },target=>OnWirelessConnected(api,target),message=>{
                    if(api.HasWireless) {
                        bridge=api;
                        WirelessWarning(WirelessPage);
                    } else WirelessPairing(address,id,message);
                });
            },true).IsDefault=true;
            ActionButton(I18n.T("رجوع"),delegate { code.Clear(); WirelessAddress(address,null); },false);
        }
    }
}
