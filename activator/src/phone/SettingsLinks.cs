using System;
using System.Collections.Generic;
using System.Linq;
using System.Windows;
using System.Windows.Automation;
using System.Windows.Controls;

namespace Sitr.Activation
{
    internal sealed partial class AssistantWindow
    {
        private static string SettingsTitle(SetupPage which) {
            return which==SetupPage.About?I18n.T("حول الهاتف"):which==SetupPage.Usb?I18n.T("تصحيح أخطاء USB"):I18n.T("التصحيح اللاسلكي");
        }
        private static string SetupHint(SetupPage which) {
            if(which==SetupPage.About)
                return I18n.T("من الضبط افتح «حول الهاتف». في سامسونج افتح «معلومات البرنامج» ثم اضغط «رقم الإصدار» ٧ مرات. إن ظهرت خيارات المطوّر بالفعل، انتقل للخطوة التالية.");
            if(which==SetupPage.Usb)
                return I18n.T("ارجع إلى الضبط وافتح «خيارات المطوّر» من أسفل القائمة أو داخل «النظام». شغّل تصحيح USB مؤقتًا ووافق لهذا الحاسوب فقط.");
            return I18n.T("من الضبط افتح «خيارات المطوّر». فعّل التصحيح اللاسلكي ثم اضغط على اسمه لتظهر طريقتا الإقران. استخدم شبكة خاصة تثق بها.");
        }
        private Button SetupButton(SetupPage which,Action back,string caption=null) {
            if(caption==null)caption=I18n.T("أين أجده؟");
            var button=Btn(caption,()=>LocateSettings(which,back),2);
            button.MinHeight=34;
            button.Padding=new Thickness(3,0,4,0);
            button.Margin=new Thickness(-5,0,0,0);
            button.HorizontalAlignment=HorizontalAlignment.Left;
            AutomationProperties.SetName(button,I18n.T("عرض خطوات ")+SettingsTitle(which)+"، "+caption);
            Explain(button,SettingsTitle(which),I18n.T("اعرض الخطوات هنا، أو اختر هاتفًا متصلًا ومصرّحًا له لفتح الإعداد عليه."));
            return button;
        }
        private void SetupStep(string number,string title,string path,string icon,SetupPage which,Action back) {
            var content=Step(number,title,"",icon,SetupHint(which));
            content.Children.Add(SetupButton(which,back,path));
            ArrangeSteps(shell.ActualHeight>0?shell.ActualHeight:Height-39);
        }

        private sealed class SettingsPhone
        {
            internal Target Phone;
            internal WifiPeer Peer;
        }
        private void LocateSettings(SetupPage which,Action back) {
            // Never pair a new phone to open Settings. On the cable page avoid
            // starting ADB altogether if there's no Android USB interface.
            // The help page intentionally stops pairing discovery. Preserve its
            // connection method while navigating to About or developer settings.
            bool wifi=wirelessScreen;
            if(!wifi && !HasAndroidInterface()) { SettingsHelp(which,back,false,wifi);return; }
            string file=toolsPath;
            Run(0,I18n.T("نتحقّق من اتصال الهاتف"),()=>{
                file=file!=null && GoogleTools.Trusted(file)?file:GoogleTools.Find();
                var devices=new List<SettingsPhone>();
                if(file==null)return devices;
                var api=new Bridge(file);
                foreach(var phone in api.Devices().Where(t=>t.Ready && !t.Virtual))
                    devices.Add(new SettingsPhone {Phone=phone});
                if(wifi) {
                    try {
                        foreach(var peer in api.Nearby(null).Where(p=>p.Connected!=null))
                            devices.Add(new SettingsPhone{Phone=peer.Connected,Peer=peer});
                    } catch(InvalidOperationException) { /* An authorised cable still works. */ }
                }
                return devices;
            },devices=>{
                if(devices.Count==0) { SettingsHelp(which,back,false,wifi);return; }
                toolsPath=file;
                Page(0,I18n.T("اختر الهاتف"),I18n.T("سنفتح صفحة الإعداد فقط. يبقى تشغيل التصحيح بيدك."),wifi);
                foreach(var item in devices) {
                    var target=item;
                    string label=item.Phone.Label;
                    if(devices.Count>1 && item.Peer!=null)label+="   ·   "+item.Peer.Address.Split(':')[0];
                    var card=WifiProfile("phone",I18n.T("فتح «")+(which==SetupPage.About?I18n.T("حول الهاتف"):I18n.T("خيارات المطوّر"))+I18n.T("» على الهاتف المحدّد.")[0],label);
                    card.Margin=new Thickness(14,9,14,9);
                    card.ColumnDefinitions.Add(new ColumnDefinition {Width=GridLength.Auto});
                    At(card,Glyph("next",Green,22),2);
                    var button=new Button {Template=DeviceTemplate(),Content=card,Cursor=System.Windows.Input.Cursors.Hand};
                    AutomationProperties.SetName(button,I18n.T("فتح الإعداد على ")+label);
                    button.Click+=(s,e)=>{ if(!working)OpenPhoneSettings(file,target,which,back); };
                    main.Children.Add(button);
                }
                Link(I18n.T("شرح الخطوات من ضبط الهاتف"),()=>SettingsHelp(which,back,false,wifi));
                ActionButton(I18n.T("رجوع"),back,false);
            },error=>SettingsHelp(which,back,false,wifi));
        }
        private void OpenPhoneSettings(string file,SettingsPhone item,SetupPage which,Action back) {
            bool wifi=wirelessScreen;
            Run(0,I18n.T("نفتح الضبط على الهاتف"),()=>{
                var api=new Bridge(file);
                try {
                    var phone=item.Peer==null?item.Phone:api.SelectWifi(item.Peer);
                    return new Activation(api).OpenSetup(phone,which);
                } finally {
                    // SelectWifi only borrows an already-open transport.
                    if(api.HasWireless)api.ClosePairing();
                }
            },result=>{
                if(result==SetupJump.Manual) { SettingsHelp(which,back,true,wifi);return; }
                string screen=result==SetupJump.About?I18n.T("حول الهاتف"):result==SetupJump.Software?I18n.T("معلومات البرنامج"):
                    result==SetupJump.Wireless?I18n.T("التصحيح اللاسلكي"):I18n.T("خيارات المطوّر");
                Page(0,I18n.T("تابع على هاتفك"),item.Phone.Label,wifi);
                Tip(I18n.T("فتحنا «")+screen+I18n.T("» على الهاتف المحدّد."),false,"check");
                Line(NextSetting(which,result),18,Ink,true,12);
                SettingsBack(which,back);
            },error=>SettingsHelp(which,back,true,wifi));
        }
        private static string NextSetting(SetupPage which,SetupJump result) {
            if(which==SetupPage.About)return (result==SetupJump.Software?"":I18n.T("في سامسونج افتح «معلومات البرنامج». "))+
                I18n.T("اضغط «رقم الإصدار» ٧ مرات، وأدخل رمز قفل هاتفك إذا طُلب.");
            if(which==SetupPage.Usb)return I18n.T("فعّل «تصحيح أخطاء USB» ثم وصّل كابل البيانات ووافق على الحاسوب الموثوق.");
            return (result==SetupJump.Wireless?"":I18n.T("فعّل «التصحيح اللاسلكي» واضغط على اسمه. "))+
                I18n.T("اختر طريقة الإقران نفسها على الهاتف والحاسوب.");
        }
        private void SettingsBack(SetupPage which,Action back) {
            ActionButton(I18n.T("العودة إلى الاتصال"),back,true);
            if(which!=SetupPage.About)ActionButton(I18n.T("لم تظهر خيارات المطوّر؟"),()=>LocateSettings(SetupPage.About,back),false);
            footer.Text=I18n.T("لن يغيّر سِتر خيارات المطوّر نيابةً عنك.");
        }
        private void SettingsHelp(SetupPage which,Action back,bool attempted,bool wifi) {
            string requested=SettingsTitle(which);
            Page(0,requested,attempted?I18n.T("تعذّر فتح الإعداد تلقائيًا. اتبع الخطوات على الهاتف."):null,wifi);
            if(which==SetupPage.About) {
                Step(I18n.T("١"),I18n.T("افتح الضبط"),I18n.T("اختر «حول الهاتف» أسفل القائمة."),"phone",I18n.T("يمكنك أيضًا كتابة «حول الهاتف» في بحث الإعدادات."));
                Step(I18n.T("٢"),I18n.T("ابحث عن «رقم الإصدار»"),I18n.T("في سامسونج افتح «معلومات البرنامج» أولًا."),"search",I18n.T("بالإنجليزية ابحث عن Build number داخل Software information."));
                Step(I18n.T("٣"),I18n.T("اضغط ٧ مرات"),I18n.T("أدخل رمز قفل الهاتف إذا طُلب."),"code",I18n.T("اضغط على رقم الإصدار حتى يؤكّد الهاتف تفعيل وضع المطوّر، ثم ارجع إلى الضبط."));
                var next=wifi?SetupPage.Wifi:SetupPage.Usb;
                ActionButton(wifi?I18n.T("التالي · التصحيح اللاسلكي"):I18n.T("التالي · تصحيح USB"),
                    ()=>SettingsHelp(next,back,false,wifi),true);
                ActionButton(I18n.T("العودة إلى الاتصال"),back,false);
                footer.Text=I18n.T("خيارات المطوّر ظاهرة؟ انتقل مباشرةً للتالي.");
                return;
            }
            Step(I18n.T("١"),I18n.T("افتح «خيارات المطوّر»"),I18n.T("أسفل الضبط أو داخل «النظام»."),"search",I18n.T("إن لم تظهر، اضغط «لم تظهر خيارات المطوّر؟» أسفل النافذة."));
            if(which==SetupPage.Usb) {
                Step(I18n.T("٢"),I18n.T("فعّل «تصحيح أخطاء USB»"),I18n.T("ستجده في قسم «تصحيح الأخطاء»."),"toggle",SetupHint(which));
                Step(I18n.T("٣"),I18n.T("وصّل كابل البيانات"),I18n.T("افتح القفل واضغط «سماح»، ثم «فحص الهاتف» هنا."),"plug",I18n.T("إذا لم يظهر طلب السماح، جرّب كابل بيانات آخر واختر «نقل الملفات» من إشعار USB."));
            } else {
                Step(I18n.T("٢"),I18n.T("فعّل التصحيح اللاسلكي"),I18n.T("وصّل الجهازين بنفس الواي فاي واضغط اسم الإعداد."),"wifi",SetupHint(which));
                Step(I18n.T("٣"),I18n.T("اختر طريقة الإقران"),I18n.T("استخدم ماسح الإعدادات أو رمزًا من ٦ أرقام."),"qr",I18n.T("اختر «إقران جهاز برمز QR» داخل التصحيح اللاسلكي. عند اختيار الأرقام، اترك نافذة الهاتف مفتوحة."));
            }
            ActionButton(I18n.T("العودة إلى الاتصال"),back,true);
            ActionButton(I18n.T("لم تظهر خيارات المطوّر؟"),()=>SettingsHelp(SetupPage.About,back,false,wifi),false);
            footer.Text=I18n.T("فعّل التصحيح مؤقتًا مع حاسوب تثق به فقط.");
        }
    }
}
