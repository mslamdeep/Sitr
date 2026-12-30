using System;
using System.ComponentModel;
using System.Diagnostics;
using System.Globalization;
using System.Linq;
using System.Net;
using System.Net.Sockets;
using System.Reflection;
using System.Security.Principal;
using System.Threading;
using System.Threading.Tasks;
using System.Windows;

namespace Sitr.Activation
{
    internal class PcHost {
        internal virtual PcDns Read(){return PcNetwork.Read();}
        internal virtual PcEngine Engine(){return PcService.Inspect();}
        internal virtual void Start(){PcService.Start();}
        internal virtual void UpdateService(Func<bool> verify){PcService.Update(verify);}
        internal virtual void Remove(){PcService.Remove();}
        internal virtual void SwitchOn(){PcNetwork.EnableTriple();}
        internal virtual void SwitchOff(){PcNetwork.DisableTriple();}
        internal virtual void Install(){PcNetwork.Install();}
        internal virtual void Restore(){PcNetwork.Restore();}

        // Negative and positive controls: an outage is never proof that a site was blocked.
        internal virtual bool Test() {
            try {
                var check=Task.Run(()=>{
                    try {
                        var ok=Dns.GetHostAddresses("example.org");
                        if(!ok.Any(Public))return false;
                        var search=Dns.GetHostAddresses("www.google.com");
                        if(!search.Any() || !search.All(ip=>ip.ToString()=="216.239.38.120" ||
                            ip.ToString()=="2001:4860:4802:32::78"))return false;
                        try {
                            var denied=Dns.GetHostAddresses("badexample.com");
                            return denied.Length==0 || denied.All(ip=>ip.Equals(IPAddress.Any) || ip.Equals(IPAddress.IPv6Any));
                        } catch(SocketException ex) {
                            return ex.SocketErrorCode==SocketError.HostNotFound || ex.SocketErrorCode==SocketError.NoData;
                        }
                    } catch(SocketException){return false;}
                });
                return check.Wait(12000) && check.Result;
            } catch(AggregateException){return false;}
        }
        private static bool Public(IPAddress ip) {
            return !IPAddress.IsLoopback(ip) && !ip.Equals(IPAddress.Any) && !ip.Equals(IPAddress.IPv6Any);
        }
    }

    // Versions that first carry this set of site and image rules. A different
    // executable digest alone cannot establish that an installed filter is older.
    internal static class FilterRelease {
        internal const int PhoneCode=30;
        internal const string PhoneVersion="0.9.3";
        internal const string Revision="2026.12.30.2";
        internal static readonly Version FirstResolver=new Version(1,22,0,0);
    }

    internal enum PcCard { New, Incomplete, Saved, Update, Review }
    internal enum PcAction { Activate, Complete, Update, ApplyAvailable, Test, Recheck }

    internal sealed class PcStatus {
        internal PcDns Dns;
        internal PcEngine Engine;
        internal bool VerifiedLegacy;
        internal PcPolicies Browsers;
        internal static bool ActiveTriple(PcDns dns){return dns!=null && dns.Triple && !dns.Conflict;}
        internal bool CanUpdateSites {get{return SiteUpdate && VerifiedLegacy && ActiveTriple(Dns);}}
        internal bool SiteUpdate {get{return Engine==PcEngine.RunningOlder || Engine==PcEngine.StoppedOlder;}}
        internal bool WordUpdate {get{return Browsers!=null && Browsers.OlderWords;}}
        internal bool FilterUpdate {get{return WordUpdate || SiteUpdate;}}
        internal string UpdateLabel() {
            if(!FilterUpdate)return "";
            return I18n.T("يتوفّر تحديث")+"  •  "+(WordUpdate?I18n.T("فلتر الكلمات"):"")+
                (WordUpdate && SiteUpdate?" + ":"")+(SiteUpdate?I18n.T("فلتر المواقع"):"");
        }
        internal string UpdateMessage() {
            if(!FilterUpdate)return "";
            string words=WordUpdate?I18n.T("فلتر الكلمات")+" ("+
                String.Join(", ",Browsers.OlderBrowsers.OrderBy(n=>n,StringComparer.Ordinal))+")":"";
            string sites=SiteUpdate?I18n.T("فلتر المواقع")+" · "+I18n.T("الفحص الثلاثي"):"";
            return I18n.T("يتوفّر تحديث")+"  •  "+FilterRelease.Revision+"\n"+
                words+(WordUpdate && SiteUpdate?"\n":"")+sites;
        }
        internal bool CanStart {get{return Dns!=null && !Dns.Conflict && !Dns.Triple && !Dns.TriplePending &&
            (!Dns.HasRoot || (Dns.Family && Dns.Owned)) && Engine==PcEngine.Absent;}}
        internal bool CanInstall {get{return Dns!=null && !Dns.Conflict && !Dns.HasRoot && !Dns.Triple && !Dns.TriplePending;}}
        // Pass this precise selection through UAC. A later state change must not broaden consent.
        internal PcOption CombinedOptions {get{
            return (Browsers.Ready & PcController.Browser) |
                (CanUpdateSites ? PcOption.UpdateTriple : CanStart ? PcOption.Triple : PcOption.None);
        }}
        internal bool TripleRunning {get{return ActiveTriple(Dns) && Engine==PcEngine.Running;}}
        internal bool WordsSaved {get{
            return Browsers.ChromeCount==1000 && Browsers.EdgeCount==1000 && Browsers.BraveCount==1000 &&
                ((Browsers.Ready|Browsers.Conflicts)&PcOption.Words)==0 && !WordUpdate;
        }}
        private bool BrowserSettingsSaved {get{
            return WordsSaved && Browsers.Ready==0 && Browsers.Conflicts==0 && !Browsers.HasAllowList;
        }}
        internal bool CombinedSettingsSaved {get{return TripleRunning && BrowserSettingsSaved;}}

        // The picker has not read DNS or tested connectivity. "Saved" only describes browser rules.
        internal PcCard Card {get{
            if(FilterUpdate)return PcCard.Update;
            if(Browsers.Conflicts!=0 || Browsers.HasAllowList ||
               (Engine!=PcEngine.Absent && Engine!=PcEngine.Running))return PcCard.Review;
            if(BrowserSettingsSaved)return PcCard.Saved;
            if(Engine!=PcEngine.Absent || Browsers.Ready!=PcController.Browser ||
               Browsers.ChromeCount+Browsers.EdgeCount+Browsers.BraveCount>0)return PcCard.Incomplete;
            return PcCard.New;
        }}

        // Never present new features under a button that promises only a rules update.
        internal PcAction NextAction {get{
            var plan=CombinedOptions;
            if(plan==PcOption.None)
                return TripleRunning || (Dns!=null && Dns.Family && !Dns.Conflict) ? PcAction.Test : PcAction.Recheck;
            if((!TripleRunning && !CanStart && !CanUpdateSites) || Browsers.Conflicts!=0 || Browsers.HasAllowList)
                return PcAction.ApplyAvailable;
            var updates=(WordUpdate?PcOption.Words:PcOption.None) | (CanUpdateSites?PcOption.UpdateTriple:PcOption.None);
            if(plan==updates)return PcAction.Update;
            return Card==PcCard.New && !Dns.HasRoot ? PcAction.Activate : PcAction.Complete;
        }}
        // The picker reads only existing Sitr policies and service metadata.
        // Network probes, asking for elevation and device discovery require a selection.
        internal static PcStatus ReadFilters() {
            var s=new PcStatus();
            using(var store=new PcRegistry())s.Browsers=PcPolicies.Read(store);
            try {s.Engine=PcService.Inspect(out s.VerifiedLegacy);}catch{s.Engine=PcEngine.Foreign;}
            return s;
        }
        internal static PcStatus Read() {
            var s=ReadFilters();
            try {s.Dns=PcNetwork.Read();}catch{s.Dns=null;}
            return s;
        }
    }

    internal sealed class PcController {
        private readonly PcHost host;
        private readonly IPcValues store;
        internal PcController(PcHost host,IPcValues store){this.host=host;this.store=store;}
        internal const PcOption Browser=PcOption.Safe|PcOption.Words|PcOption.YouTube;
        internal static bool Valid(PcOption x) {
            var route=x&~Browser;
            return x!=PcOption.None && (route==PcOption.None || route==PcOption.Family ||
                route==PcOption.Triple || route==PcOption.UpdateTriple);
        }
        // Only an unsuccessful first installation may be removed. An update
        // preserves both the existing service registration and the DNS route.
        private void RollbackNewService(bool attemptedSwitch) {
            var dns=host.Read();
            if(attemptedSwitch && dns.TriplePending)host.SwitchOff();
            dns=host.Read();
            if(dns.Triple || dns.TriplePending || dns.Conflict)
                throw new InvalidOperationException(I18n.T("لم تتأكد استعادة DNS. أبقينا الخدمة لتفادي قطع الاتصال."));
            var engine=host.Engine();
            if(engine!=PcEngine.Foreign && engine!=PcEngine.Absent)host.Remove();
        }
        private void Enable() {
            var state=new PcStatus { Dns=host.Read(), Engine=host.Engine() };
            if(!state.CanStart)
                throw new InvalidOperationException(I18n.T("تغيّرت إعدادات الخدمة. أعد الفحص أولًا."));
            bool attemptedSwitch=false;
            try {
                host.Start();
                if(host.Engine()!=PcEngine.Running)throw new InvalidOperationException(I18n.T("لم تبدأ خدمة سِتر المحلية."));
                attemptedSwitch=true;
                host.SwitchOn();
                if(!PcStatus.ActiveTriple(host.Read()) || !host.Test() || host.Engine()!=PcEngine.Running || !PcStatus.ActiveTriple(host.Read()))
                    throw new InvalidOperationException(I18n.T("لم ينجح اختبار الحجب والبحث الآمن. تراجعنا عن الفحص الثلاثي."));
            } catch {
                RollbackNewService(attemptedSwitch);
                throw;
            }
        }

        internal void Change(PcOption x) {
            if(!Valid(x))throw new ArgumentException();
            if((x&PcOption.UpdateTriple)!=0) {
                var state=new PcStatus { Dns=host.Read(), Engine=host.Engine() };
                if(!state.SiteUpdate || !PcStatus.ActiveTriple(state.Dns))
                    throw new InvalidOperationException(I18n.T("تغيّرت إعدادات الخدمة. أعد الفحص أولًا."));
                host.UpdateService(()=>host.Engine()==PcEngine.Running && PcStatus.ActiveTriple(host.Read()) &&
                    host.Test() && host.Engine()==PcEngine.Running && PcStatus.ActiveTriple(host.Read()));
            } else if((x&PcOption.Triple)!=0)Enable();
            bool dns=(x&PcOption.Family)!=0;
            if(dns) {
                var before=host.Read();
                if(before.Conflict || before.HasRoot || before.Triple || before.TriplePending)
                    throw new InvalidOperationException(I18n.T("وجدنا سياسة DNS سابقة. أعد الفحص."));
            }
            try {
                if(dns) {
                    host.Install();
                    if(!host.Test())throw new InvalidOperationException(I18n.T("لم ينجح فحص DNS والبحث الآمن. رفعنا قاعدة سِتر الجديدة."));
                }
                if((x&Browser)!=0)PcPolicies.Apply(store,x&Browser);
            } catch {
                if(dns && host.Read().Owned)host.Restore();
                // The service has passed its controls. A browser failure rolls back only
                // the policy writes, never a verified resolver or an earlier installation.
                if((x&(PcOption.Triple|PcOption.UpdateTriple))!=0)
                    throw new InvalidOperationException(DesktopText.BrowserIncomplete);
                throw;
            }
        }

        internal static string Summary(PcOption x) {
            if(!Valid(x))throw new ArgumentException();
            string notice=I18n.T("تبقى الحماية بعد إغلاق المساعد. لا يتيح سِتر إلغاءها من التطبيق.");
            return I18n.T("سيثبّت سِتر الحماية المحدّدة لجميع مستخدمي هذا الحاسوب مع الحفاظ على سياسات المسؤول الأخرى.")+
                ((x&PcOption.UpdateTriple)!=0?"\n\n"+DesktopText.UpdateSitesInfo:"")+
                ((x&PcOption.Triple)!=0?"\n\n"+I18n.T("تثبيت خدمة SitrFamilyDNS وتشغيلها مع ويندوز وتحويل DNS العام إليها. ترسل أسماء النطاقات مشفّرة إلى CleanBrowsing وCloudflare Family وAdGuard Family. قد تُحجب إعلانات ومتتبّعات وقد ينقطع التصفّح إذا توقفت الخدمة. تبقى استثناءات DNS الخاصة كما هي.")+" "+DesktopText.ResolverFallback:"")+
                ((x&PcOption.Family)!=0?I18n.T("\n• توجيه DNS العام إلى CleanBrowsing Family. قد تصل أسماء النطاقات دون تشفير."):"")+
                ((x&PcOption.Safe)!=0?I18n.T("\n• فرض البحث الآمن في Google وBing حيثما يتوفر واستخدام DNS النظام في Brave وChrome وEdge."):"")+
                ((x&PcOption.Words)!=0?I18n.T("\n• إضافة قواعد الكلمات الناقصة في Brave وChrome وEdge وتحديث قواعد سِتر السابقة."):"")+
                ((x&PcOption.YouTube)!=0?I18n.T("\n• تشغيل التقييد المعتدل ليوتيوب في Brave وChrome وEdge."):"")+
                "\n\n"+notice;
        }

        internal static int Request(PcOption x) {
            if(!Valid(x))return 3;
            try {
                var start=new ProcessStartInfo(Assembly.GetExecutingAssembly().Location,
                    "--pc-confirm "+((int)x).ToString(CultureInfo.InvariantCulture)+" "+I18n.Tag) {
                    UseShellExecute=true,Verb="runas",WorkingDirectory=Environment.SystemDirectory
                };
                using(var child=Process.Start(start)){child.WaitForExit();return child.ExitCode;}
            } catch(Win32Exception e){return e.NativeErrorCode==1223?2:3;}
        }

        // No silent switch. Even an already-elevated caller must review and approve this fixed action.
        internal static int Confirm(string[] args) {
            int code;
            if(args.Length!=3 || args[0]!="--pc-confirm" ||
               !Int32.TryParse(args[1],NumberStyles.None,CultureInfo.InvariantCulture,out code) ||
               !Valid((PcOption)code) || !I18n.Select(args[2],false))return 3;
            using(var user=WindowsIdentity.GetCurrent())
                if(!new WindowsPrincipal(user).IsInRole(WindowsBuiltInRole.Administrator))return 3;
            string title=I18n.T("سِتر  •  حماية الحاسوب");
            var rtl=I18n.Rtl ? MessageBoxOptions.RightAlign|MessageBoxOptions.RtlReading : 0;
            var x=(PcOption)code;
            if(MessageBox.Show(Summary(x)+I18n.T("\n\nهل تريد المتابعة؟"),title,MessageBoxButton.YesNo,
                MessageBoxImage.Question,MessageBoxResult.No,rtl)!=MessageBoxResult.Yes)return 2;
            try {
                bool created;
                using(var gate=new Mutex(false,@"Global\Sitr.Windows.Protection.1",out created)) {
                    if(!created)return 4;
                    using(var values=new PcRegistry())new PcController(new PcHost(),values).Change(x);
                }
                return 0;
            } catch(Exception e) {
                string message=e is InvalidOperationException && (I18n.KnownMessage(e.Message) || e.Message==DesktopText.BrowserIncomplete)
                    ?e.Message:I18n.T("تعذّر إكمال التغيير. راجع حالة الخدمة والسياسات في صفحة حماية الحاسوب.");
                MessageBox.Show(message,title,MessageBoxButton.OK,MessageBoxImage.Warning,MessageBoxResult.OK,rtl);
                return 1;
            }
        }
    }
}
