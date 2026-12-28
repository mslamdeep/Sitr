using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using System.Security;
using System.Text;

namespace Sitr.Activation
{
    // Scripted adb replies only. Never launch adb or access the network in these tests.
    internal static class WirelessTests
    {
        private const string Ip="192.168.10.8", Endpoint=Ip+":39123", Pair=Ip+":37001";
        private const string Guid="adb-EXAMPLE-Az1y33", Alias=Guid+"._adb-tls-connect._tcp";
        private const string Record=Guid+"\t_adb-tls-connect._tcp\t"+Endpoint;
        private const string QrName="studio-NzB7h9Abcd", QrSecret="Az0123456789yxW0";
        private const string PairRecord="\t_adb-tls-pairing._tcp.\t"+Pair;
        private const string QrCache=Record+"\r\n"+QrName+PairRecord, CodeCache=Record+"\n"+Guid+PairRecord;
        private const string Details=" device product:x model:SM_TEST device:foo transport_id:23";
        private const string Local="List of devices attached\nUSB_TEST device model:SM_TEST transport_id:2\n"+
            "adb-OTHER-DEVICE._adb-tls-connect._tcp device model:Other transport_id:9\n";
        private static void Check(bool ok,string message) {
            if(!ok) throw new Exception("Wireless test failed: "+message);
        }
        private static void Refuse(Action test,string message) {
            try { test(); }
            catch(InvalidOperationException) { return; }
            throw new Exception("Expected wireless refusal: "+message);
        }
        private static SecureString Code(string sample) {
            var password=new SecureString();
            foreach(char c in sample) password.AppendChar(c);
            password.MakeReadOnly();
            return password;
        }
        private sealed class Fake
        {
            internal readonly List<string> Calls=new List<string>();
            internal bool Auto=true,BadSerial,Paired,Fail,Changed,WrongGuid;
            internal int AutoDelay,BusyClose,SlowClose;
            internal bool Closing,ChangedModel,Qr;
            internal string Existing="",Active="",Cache=Record;
            internal Reply Invoke(string command,int timeout,Action<StreamWriter> stdin) {
                Calls.Add(command);
                Check(!command.Contains("021345") && !command.Contains(QrSecret) && timeout>0,"secret stayed out of argument list");
                Check((stdin!=null)==(command=="pair "+Pair),"input only for pairing");
                if(command=="devices -l") {
                    if(Closing && SlowClose--<=0)Active="";
                    string row=Details.Replace("23",Changed?"55":"23").Replace("SM_TEST",ChangedModel?"DIFFERENT":"SM_TEST");
                    return new Reply(0,Local+Existing+(Active=="" || AutoDelay-- > 0?"":Active+row));
                }
                if(command=="mdns services") return new Reply(0,"List of discovered mdns services\n"+Cache);
                if(command=="pair "+Pair) {
                    using(var stream=new MemoryStream())
                    using(var writer=new StreamWriter(stream,new UTF8Encoding(false))) {
                        stdin(writer);
                        Check(stream.ToArray().SequenceEqual(Encoding.ASCII.GetBytes((Qr?QrSecret:"021345")+"\n")),
                            "ASCII secret and one LF, including leading zero");
                    }
                    if(Fail) return new Reply(0,"Failed: pairing rejected");
                    Paired=true;
                    if(Auto) Active=Alias;
                    return new Reply(0,"Enter pairing code: Successfully paired to "+Pair+" [guid="+(WrongGuid?"adb-other-111111":Guid)+"]");
                }
                if(command=="connect "+Endpoint && Paired && !Auto) {
                    Active=Endpoint;
                    return new Reply(0,"connected to "+Endpoint);
                }
                if(command=="-t 23 get-serialno" && Paired) return new Reply(0,BadSerial?"USB_TEST":Active);
                if(command=="disconnect "+Active && Active!="") {
                    if(BusyClose-- > 0)return new Reply(1,"unavailable");
                    string value=Active; Closing=true;
                    if(SlowClose<=0)Active="";
                    return new Reply(0,"disconnected "+value);
                }
                throw new Exception("Unexpected wireless command: "+command);
            }
            internal bool Disconnected { get { return Calls.Any(c=>c.StartsWith("disconnect ")); } }
        }

        private static void Discovery() {
            foreach(string invalid in new[] {Record,QrName+PairRecord,CodeCache,
                QrCache.Replace(QrName,"studio-otherPhone"),QrCache.Replace(Pair,Endpoint),
                QrCache.Replace(Pair,"192.168.10.9:37001"),QrCache.Replace(Pair,Ip+":5555"),
                QrCache.Replace(Ip,"8.8.8.8"),QrCache.Replace(Guid,"bad!identifier"),
                QrCache+"\n"+Record.Replace(Guid,"adb-Other"),
                QrCache+"\n"+Record.Replace(Ip,"192.168.10.9"),
                QrCache+"\n"+Guid+PairRecord.Replace("37001","37002")}) {
                var bad=new Fake {Cache=invalid};
                Check(new WirelessSession(bad.Invoke).Nearby(QrName).Count==0,"ignore mismatched or ambiguous QR service");
                Check(bad.Calls.SequenceEqual(new[]{"devices -l","mdns services"}),"discovery only reads local ADB lists");
            }
            var f=new Fake {Cache=QrCache,Qr=true};
            var session=new WirelessSession(f.Invoke);
            Refuse(()=>session.Nearby("studio-a\nb"),"bad QR name");
            Check(f.Calls.Count==0,"invalid name before discovery");
            Check(session.Nearby(null).Count==0,"QR hidden in numeric mode");
            var peer=session.Nearby(QrName).Single();
            Check(peer.Connected==null && peer.Address==Endpoint && peer.Port=="37001" &&
                peer.Id==Guid && peer.PairingId==QrName,"one unique QR service paired with its connection record");
            f.Cache=QrCache+"\n"+QrName+PairRecord;
            Check(session.Nearby(QrName).Count==1,"duplicate announcement for the same endpoint is harmless");
            f.Cache=QrCache+"\n"+QrName+PairRecord.Replace(Ip,"192.168.10.9");
            try {
                session.Nearby(QrName);
                throw new Exception("Expected explicit QR conflict for multiple endpoints");
            } catch(WirelessSession.QrConflict) { }
            foreach(string invalid in new[]{"123456",QrSecret+"1",QrSecret.Replace('z','\n'),QrSecret.Replace('z','١')}) {
                using(var wrong=Code(invalid))Refuse(()=>session.Pair(peer,QrName,wrong),"QR password format");
            }
            using(var password=Code(QrSecret)) {
                Refuse(()=>session.Pair(peer,QrName,password),"a second phone scanned the QR before pairing");
                foreach(string changed in new[]{Record,CodeCache,QrCache.Replace(Guid,"adb-New"),
                    QrCache.Replace("39123","39124"),QrCache.Replace("37001","37009")}) {
                    f.Cache=changed;
                    Refuse(()=>session.Pair(peer,QrName,password),"stale QR information");
                }
                f.Cache=QrCache;
                f.Existing=Alias+Details;
                Refuse(()=>session.Pair(peer,QrName,password),"phone connected by another program");
                f.Existing="";
                Check(!f.Paired && !f.Disconnected,"no unconfirmed phone touched");
                Check(session.Pair(peer,QrName,password).Serial==Alias,"paired using exact QR service");
                Check(session.Disconnect() && f.Disconnected,"close only our new transport");
            }
            var numeric=new Fake{Cache=CodeCache};
            var pinSession=new WirelessSession(numeric.Invoke);
            using(var pin=Code("٠٢١٣٤٥")) {
                var offer=pinSession.Nearby(null).Single();
                numeric.Cache=Record+"\n"+"adb-WRONG-230188"+PairRecord;
                Check(pinSession.Nearby(null).Count==0,"unrelated code service");
                numeric.Cache=Record+"\n"+"adb-EXAMPLE-230188"+PairRecord;
                Refuse(()=>pinSession.Pair(offer,null,pin),"code service changed");
                Check(!numeric.Paired,"no PIN sent to changed service");
                var current=pinSession.Nearby(null).Single();
                Check(pinSession.Pair(current,null,pin).Ready && pinSession.Disconnect(),"numeric discovery with distinct service suffix");
            }
        }

        private static void AlreadyPaired() {
            foreach(string serial in new[]{Alias,Alias+".",Endpoint}) {
                var f=new Fake{Paired=true,Active=serial};
                var session=new WirelessSession(f.Invoke);
                var peer=session.Nearby(QrName).Single();
                Check(peer.Connected.Ready && peer.Connected.Model=="SM TEST" && peer.Port==null,"ready phone with model");
                Check(f.Calls.SequenceEqual(new[]{"devices -l","mdns services"}),"wait for explicit selection");
                var selected=session.Select(peer);
                Check(selected.Serial==serial && f.Calls.Contains("-t 23 get-serialno"),"validated selected transport");
                Check(session.Current(Local+serial+Details).Single().Same(selected),"single pre-existing target");
                Check(session.Disconnect() && !f.Disconnected && f.Active==serial,"prior session preserved");
                Refuse(()=>session.Select(peer),"no reuse of closed session");
            }
            var bad=new Fake{Paired=true,Active=Alias};
            var probe=new WirelessSession(bad.Invoke);
            var chosen=probe.Nearby(null).Single();
            bad.Changed=true;
            Refuse(()=>probe.Select(chosen),"transport changed before selection");
            bad.Changed=false;
            bad.BadSerial=true;
            Refuse(()=>probe.Select(chosen),"pre-existing serial mismatch");
            Check(probe.Disconnect() && !bad.Disconnected,"failed selection never takes ownership");
            foreach(string prior in new[]{Alias+Details.Replace(" device "," offline "),
                Alias+Details+"\n"+Endpoint+Details.Replace("23","24"),Alias+Details.Replace("23","2")}) {
                var unavailable=new Fake{Existing=prior,Cache=CodeCache};
                Check(new WirelessSession(unavailable.Invoke).Nearby(null).Count==0,"skip unavailable or ambiguous phone");
            }
        }

        private sealed class Profile : IBridge {
            internal string Name;
            internal bool Switched;
            internal int Reads;
            public List<Target> Devices() {
                var phone=WirelessSession.Find(Local+Alias+Details,Alias);
                if(Switched && Reads>0)phone.Transport="24";
                return new List<Target>{phone};
            }
            public Reply Send(Target target,string command,int timeout) {
                if(command!="shell settings get global device_name" || target.Serial!=Alias)
                    throw new Exception("Unexpected profile request");
                Reads++;
                return new Reply(0,Name);
            }
            public bool OnlyUsb(Target phone) { return false; }
        }
        private static void Invitations() {
            using(var a=new SecureString())
            using(var b=new SecureString()) {
                string first=AssistantWindow.QrCredentials(a),second=AssistantWindow.QrCredentials(b);
                Check(a.IsReadOnly() && a.Length==16 && first.Length==17 && first.StartsWith("studio-")
                    && first!=second,"unique short-lived QR services");
                var qr=PairingQr.Render(first,a);
                Check(qr.IsFrozen && qr.PixelWidth==225 && qr.PixelHeight==225,"local square QR");
                bool refused=false;
                try { PairingQr.Render(first,null); } catch(ArgumentException) { refused=true; }
                Check(refused,"only a real pairing invitation may produce a QR code");
                refused=false;
                try { PairingQr.Render("sitr://setup/wifi",a); } catch(ArgumentException) { refused=true; }
                Check(refused,"no app-only shortcut before installation");
                var fake=new Fake { Cache=QrCache.Replace(QrName,first) };
                var session=new WirelessSession(fake.Invoke);
                Check(session.Nearby(second).Count==0 && session.Nearby(first).Single().Port=="37001",
                    "a scan for a previous invitation cannot pair with a new one");
            }
            var api=new Profile{Name="هاتف أحمد"};
            var target=api.Devices().Single();
            Check(AssistantWindow.NamedPhone(api,target).WifiName==api.Name && api.Reads==1 &&
                target.Same(api.Devices().Single()),"optional name does not change identity");
            foreach(string value in new[]{"null","SM-TEST","\u202eA","Phone\nB","Permission denied",new string('a',48)}) {
                api.Name=value;
                Check(AssistantWindow.NamedPhone(api,api.Devices().Single()).WifiName==null,"fallback to model");
            }
            api=new Profile{Name="Phone",Switched=true};
            Check(AssistantWindow.NamedPhone(api,api.Devices().Single()).WifiName==null,"discard name after switch");
        }
        internal static void Run() {
            Invitations();
            Discovery();
            AlreadyPaired();
            foreach(var value in new[] {"10.0.0.1:1024","172.16.2.1:51201","172.31.2.7:65535",Endpoint})
                Check(WirelessSession.Address(value)==value,"private address "+value);
            Check(WirelessSession.Address("١٩٢.١٦٨.١٠.٨:٣٩١٢٣")==Endpoint,"Arabic input");
            Check(WirelessSession.PairAddress(Endpoint,"۳۷۰۰۱")==Pair,"Persian input");
            foreach(var invalid in new[] {null,"", "127.0.0.1:45678","8.8.8.8:40010","172.15.2.3:45142",
                "172.32.1.1:23456","169.254.1.1:33333","10.2.3:30001","192.168.010.1:30010",
                "192.168.0.256:30001","10.0.0.1:5555","10.0.0.1:65536","10.0.0.1:80","foo:44000",
                "::1","10.0.0.1:37777\n","10.0.0.1:37777 -a","10.0.0.1:37777;exit"})
                Check(WirelessSession.Address(invalid)==null,"unsafe address");
            foreach(string invalid in new[] { "39123","5555","37001&cmd","01024","65536","10.0.0.3:37001","-f" })
                Check(WirelessSession.PairAddress(Endpoint,invalid)==null,"no repeated port or second host");
            Check(WirelessSession.ServiceId(Record.Replace("-connect","-pairing"),Endpoint)==null,"pairing record is not TLS connection");
            Check(WirelessSession.ServiceId(Record.Replace("._tcp","._tcp.")+"\r\n",Endpoint)==Guid,"Windows mDNS line endings");
            Refuse(()=>WirelessSession.ServiceId(Record+"\n"+Record.Replace(Guid,"adb-Other"),Endpoint),"conflicting GUIDs");
            Refuse(()=>WirelessSession.ServiceId(Record+"\n"+Record.Replace(Endpoint,Pair),Endpoint),"conflicting endpoints");
            Refuse(()=>WirelessSession.Find(Local+Alias+Details+"\n"+Endpoint+Details,Alias),"duplicate transport");
            Refuse(()=>WirelessSession.Find(Local+Alias+Details+"\n"+Alias+Details,Alias),"duplicate serial");
            Check(WirelessSession.Find(Local+Alias+Details,Endpoint)==null,"no related-by-model guessing");
            Check(Target.Parse(Local+Alias+Details+"\n"+Endpoint+Details).Count==1,"USB list excludes wireless");

            foreach(var value in new[]{"","12345","1234567","12\n456","12345 "}) {
                var f=new Fake();
                using(var invalid=Code(value)) Refuse(()=>new WirelessSession(f.Invoke).Connect(Endpoint,"37001",invalid,Guid),"invalid code");
                Check(f.Calls.Count==0,"invalid input makes no calls");
            }
            using(var secret=Code("٠٢١٣٤٥")) {
                var changed=new Fake();
                var pending=new WirelessSession(changed.Invoke);
                string prior=pending.CheckEndpoint(Endpoint);
                Check(prior==Guid && !changed.Paired,"address preflight only");
                changed.Cache=Record.Replace(Guid,"adb-Second");
                Refuse(()=>pending.Connect(Endpoint,"37001",secret,prior),"phone changed before pairing");
                Check(!changed.Paired,"did not send secret to a changed device");
                var busy=new Fake {Existing=Alias+Details};
                Refuse(()=>new WirelessSession(busy.Invoke).CheckEndpoint(Endpoint),"prior connection before code entry");
                Check(!busy.Paired && !busy.Disconnected,"left existing session intact");
                foreach(bool auto in new[]{true,false}) {
                    var f=new Fake {Auto=auto};
                    var session=new WirelessSession(f.Invoke);
                    var target=session.Connect(Endpoint,"37001",secret,Guid);
                    string serial=auto?Alias:Endpoint;
                    Check(target.Serial==serial && target.Model=="SM TEST" && target.Ready,"paired transport");
                    Check(session.Current(Local+serial+Details).Single().Same(target),"session still valid");
                    Check(f.Calls.Contains("connect "+Endpoint)!=auto,"explicit connect only when needed");
                    Refuse(()=>session.Current(Local+serial+Details.Replace(" device "," offline ")),"transport offline");
                    Check(session.Disconnect() && session.Disconnect(),"idempotent close");
                    Check(f.Calls.Count(c=>c.StartsWith("disconnect"))==1 && f.Calls.Contains("disconnect "+serial),"targeted close");
                    Refuse(()=>session.Current(Local+serial+Details),"no stale target");
                }
                foreach(var f in new[]{new Fake {Existing=Alias+Details},new Fake {Existing=Endpoint+Details},
                    new Fake {Cache="no record"},new Fake {Fail=true},new Fake {WrongGuid=true}}) {
                    Refuse(()=>new WirelessSession(f.Invoke).Connect(Endpoint,"37001",secret,Guid),"unconfirmed session");
                    Check(!f.Disconnected && !f.Calls.Any(c=>c.StartsWith("connect ")||c.StartsWith("-t ")),"no unverified transport touched");
                }
                var wrong=new Fake { BadSerial=true };
                Refuse(()=>new WirelessSession(wrong.Invoke).Connect(Endpoint,"37001",secret,Guid),"serial mismatch");
                Check(wrong.Disconnected,"cleanup on failure");
                var delayed=new Fake { AutoDelay=1, SlowClose=1 };
                var asyncSession=new WirelessSession(delayed.Invoke);
                Check(asyncSession.Connect(Endpoint,"37001",secret,Guid).Serial==Alias &&
                    !delayed.Calls.Any(c=>c.StartsWith("connect ")),"delayed auto-connect must not spawn another transport");
                Check(asyncSession.Disconnect() && delayed.Calls.Count(c=>c.StartsWith("disconnect "))==1,
                    "disconnect may be acknowledged before the transport disappears");
                var busyClose=new Fake { BusyClose=1 };
                var installed=new WirelessSession(busyClose.Invoke);
                installed.Connect(Endpoint,"37001",secret,Guid);
                Check(!WirelessSession.Release(ref installed) && installed!=null && installed.PendingCleanup,
                    "failed release retains the original target");
                Refuse(()=>installed.Current(Local+Alias+Details),"no device reads while closing");
                Refuse(()=>installed.Connect(Endpoint,"37001",secret,Guid),"no new pairing while closing");
                Check(WirelessSession.Release(ref installed) && installed==null &&
                    busyClose.Calls.Count(c=>c=="disconnect "+Alias)==2,"retry actually retries the same transport");
                var failedPair=new Fake { BadSerial=true, BusyClose=1 };
                var unfinished=new WirelessSession(failedPair.Invoke);
                Refuse(()=>unfinished.Connect(Endpoint,"37001",secret,Guid),"pairing may fail after connecting");
                Check(unfinished.PendingCleanup && WirelessSession.Release(ref unfinished) && unfinished==null,
                    "retry cleanup after an incomplete handshake");
                var replacement=new Fake();
                var live=new WirelessSession(replacement.Invoke);
                live.Connect(Endpoint,"37001",secret,Guid);
                Refuse(()=>live.Current(Local+Alias+Details.Replace("23","28")),"transport replacement");
                Refuse(()=>live.Current(Local+Alias+Details),"recycled transport ID before cleanup");
                Check(!live.Disconnect() && !replacement.Disconnected,"no cleanup of previously replaced transport");
                replacement.Changed=true;
                Check(!live.Disconnect() && !replacement.Disconnected,"never disconnect replacement transport");
                replacement.Changed=false;
                Check(!live.Disconnect() && !replacement.Disconnected,"a recycled transport cannot be disconnected by a later retry");
                replacement.Active="";
                Check(live.Disconnect() && !replacement.Disconnected,"manual removal clears retained state");
                var newModel=new Fake();
                var sameId=new WirelessSession(newModel.Invoke);
                sameId.Connect(Endpoint,"37001",secret,Guid);
                newModel.ChangedModel=true;
                Check(!sameId.Disconnect() && !newModel.Disconnected,"changed model despite same transport ID");
            }
        }
    }
}
