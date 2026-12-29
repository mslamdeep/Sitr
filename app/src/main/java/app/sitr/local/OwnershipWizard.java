package app.sitr.local;

import static app.sitr.local.SitrViews.*;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.text.Layout;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/** No intent or extra can create ownership. Only Android's live DPM state selects the next step. */
final class OwnershipWizard {
    private final Activity app;
    private final SitrViews ui;
    private final LinearLayout body;
    private final AlertDialog dialog;

    OwnershipWizard(Activity app) {
        this(app, I18n.t("إدارة الجهاز"));
    }
    private OwnershipWizard(Activity app, String heading) {
        this.app = app;
        ui = new SitrViews(app);
        ScrollView scroll = new ScrollView(app);
        scroll.setLayoutDirection(I18n.layoutDirection());
        body = ui.layout(false);
        body.setPadding(ui.dp(21),ui.dp(17),ui.dp(21),ui.dp(18));
        scroll.addView(body);
        ui.text(body,heading,21,INK,true,0).setAccessibilityHeading(true);
        ui.divider(body,12);
        dialog = new AlertDialog.Builder(app)
                .setView(scroll).setNegativeButton(I18n.t("إغلاق"),null).create();
    }

    private void paragraph(String text) { ui.text(body,text,15,MUTED,false,8); }
    private void title(String text) { ui.text(body,text,17,INK,true,16).setAccessibilityHeading(true); }
    private void warning(String text) {
        TextView note=ui.text(body,text,15,0xff854320,true,10);
        note.setPadding(ui.dp(13),ui.dp(9),ui.dp(13),ui.dp(9));
        note.setBackground(ui.shape(ui.night?0xff392c23:0xfffff1df,13));
    }
    private void identity() {
        LinearLayout details = ui.layout(false);
        details.setBackground(ui.shape(ui.fill(FAINT),14));
        details.setPadding(ui.dp(13),ui.dp(11),ui.dp(13),ui.dp(13));
        ui.add(body,details,12);
        ui.text(details,I18n.t("اسم المكوّن في سِتر"),14,GREEN,true,0);
        code(details,EnrollmentIdentity.TARGET);
        ui.text(details,I18n.t("بصمة شهادة سِتر (SHA-256)"),14,GREEN,true,12);
        code(details,EnrollmentIdentity.SIGNER);
    }
    private void code(LinearLayout parent, String value) {
        TextView line = ui.text(parent,value,14,INK,false,4);
        line.setLayoutDirection(View.LAYOUT_DIRECTION_LTR);
        line.setTextDirection(View.TEXT_DIRECTION_LTR);
        line.setTypeface(Typeface.MONOSPACE);
        line.setBreakStrategy(android.graphics.text.LineBreaker.BREAK_STRATEGY_SIMPLE);
        line.setHyphenationFrequency(Layout.HYPHENATION_FREQUENCY_NONE);
        line.setTextIsSelectable(true);
    }
    private void action(String label,boolean primary,Runnable next) {
        ui.button(body,label,primary ? GREEN : FAINT,primary ? Color.WHITE : GREEN,
                () -> { dialog.dismiss(); next.run(); }).setFilterTouchesWhenObscured(true);
    }

    // These private components are absent from the standard distribution.
    static android.content.pm.ActivityInfo phoneOption(Activity app, String name) {
        try {
            android.content.pm.ActivityInfo info = app.getPackageManager().getActivityInfo(
                    new android.content.ComponentName(app, "app.sitr.local." + name), 0);
            if (info.enabled && !info.exported && info.applicationInfo.uid == android.os.Process.myUid())
                return info;
        } catch (android.content.pm.PackageManager.NameNotFoundException absent) {
            // Normal distribution.
        }
        return null;
    }

    static void openPhoneOption(Activity app, android.content.pm.ActivityInfo info) {
        if (EnrollmentIdentity.manager(app) == EnrollmentIdentity.Manager.NO_VISIBLE_OWNER)
            app.startActivityForResult(new Intent().setClassName(app, info.name), ActivationGuideActivity.REQUEST);
    }

    static void windowsGuide(Activity app, Runnable recheck) {
        if (EnrollmentIdentity.manager(app) != EnrollmentIdentity.Manager.NO_VISIBLE_OWNER) {
            recheck.run();
            return;
        }
        ActivationGuideActivity.launch(app);
    }

    void show(Policy policy, boolean pin, Runnable create, Runnable approve, Runnable launch,
              Runnable toggle, Runnable unlock, Runnable check, Runnable reopen, Runnable rebuild) {
        EnrollmentIdentity.Manager role = EnrollmentIdentity.manager(app);
        switch (role) {
            case SELF:
                title(I18n.t("أكّد أندرويد أن سِتر مالك الجهاز"));
                paragraph(Enrollment.origin(app));
                paragraph(I18n.t("راجع قيود الشبكة والتطبيقات. قد تبقى قيود المدير السابق سارية، ولا يزيلها سِتر تلقائيًا."));
                if (!pin) {
                    paragraph(I18n.t("أنشئ رمز الحماية واحفظه في مكان آمن. ستحتاج إليه لرفع القيود."));
                    action(I18n.t("إنشاء رمز الحماية"),true,create);
                } else if (policy.hasInheritedDnsRestriction()) {
                    title(I18n.t("قفل سابق على إعدادات DNS"));
                    paragraph(I18n.t("لتفعيل حجب المواقع، راجع خادم DNS أولًا ثم ارفع القيد السابق برمزك. سيبقى عنوان الخادم كما هو."));
                    action(I18n.t("رفع قيد DNS السابق بالرمز"),true,unlock);
                } else {
                    boolean managed = policy.isManaged();
                    paragraph(managed ? policy.hasFilter() && policy.isEnforced() ?
                            I18n.t("الإعدادات مقفلة. افحص الحماية للتأكّد من عمل الحجب على شبكتك.") :
                            I18n.t("أعد بناء الحماية برمز الورقة لاستكمال الإعدادات الناقصة. تبقى إدارة سِتر وبيانات الهاتف محفوظة.") :
                            I18n.t("يختبر سِتر حجب المواقع على شبكتك ثم يقفل إعدادات DNS برمزك."));
                    if (managed) action(I18n.t("إعادة بناء الحماية"),!policy.isEnforced(),rebuild);
                    action(managed ? I18n.t("رفع قيود سِتر بالرمز") : I18n.t("تفعيل حجب المواقع"),!managed,toggle);
                }
                action(I18n.t("فحص الحماية"),false,check);
                break;
            case ANDOFF_VERIFIED:
                title(I18n.t("نقل الإدارة من Andoff إلى سِتر"));
                paragraph(I18n.t("تحقّق سِتر من توقيع التطبيقين. يدير Andoff الجهاز وهو وحده يستطيع بدء النقل."));
                warning(I18n.t("لا تحذف Andoff ولا تضغط «Revoke»."));
                title(I18n.t("١. راجع ما سيتغيّر"));
                paragraph(I18n.t("قد يفتح Andoff الإعدادات ويسمح بإعادة ضبط المصنع. قد تنتقل قيوده إلى سِتر، والعودة إلى Andoff غير مضمونة."));
                paragraph(I18n.t("تابع فقط إذا كنت مالك الجهاز ومخوّلًا بنقل الإدارة. توقّف إذا كنت تعتمد على قيود أخرى."));
                title(I18n.t("٢. تحقّق من هوية سِتر"));
                paragraph(I18n.t("تحقّق من مصدر ملف سِتر وطابق بصمة توقيعه قبل النقل. قد لا يعرض Andoff البصمة."));
                identity();
                title(I18n.t("٣. أكمل النقل في Andoff"));
                paragraph(I18n.t("في الإصدار الذي اختبرناه، فعّل «Turn on advanced mode» من الإعدادات عند الحاجة. افتح «Protection Features» ثم «General» ثم «Transfer ownership»."));
                paragraph(I18n.t("اقرأ التحذير والصق اسم المكوّن في خانة «Component-Name». تأكّد أن اسم التطبيق هو «سِتر»، ثم وافق وعُد إلى سِتر."));
                warning(I18n.t("إذا غاب خيار النقل أو تعذّرت مطابقة الهوية فتوقّف. صلاحية المسؤول العادي لا تكفي."));
                if (!pin) action(I18n.t("إنشاء رمز الحماية أولًا"),true,create);
                else if (Enrollment.pending(app)) {
                    paragraph(I18n.t("لم يؤكّد أندرويد النقل بعد. تسري موافقتك في سِتر لمدة ١٥ دقيقة من تأكيد الرمز. إلغاؤها أو انتهاء مدتها لا يوقف نقلًا بدأه Andoff."));
                    action(I18n.t("نسخ المكوّن وفتح Andoff"),true,launch);
                    action(I18n.t("إلغاء الموافقة المحلية"),false,() -> { Enrollment.cancel(app); reopen.run(); });
                } else {
                    paragraph(I18n.t("عند تأكيد موافقتك بالرمز، سينسخ سِتر اسم المكوّن ويفتح Andoff. يبقى قرار النقل لك هناك."));
                    action(I18n.t("تأكيد الموافقة بالرمز وفتح Andoff"),true,approve);
                }
                action(I18n.t("إعادة فحص الملكية"),false,reopen);
                break;
            case ANDOFF_UNKNOWN:
                title(I18n.t("تعذّر التحقق من نسخة Andoff"));
                paragraph(I18n.t("يدير الجهاز تطبيق باسم Andoff. تعذّر التحقق من توقيعه أو مكوّن الإدارة، لذا لن يفتح سِتر طلب النقل. أبقِ الإدارة الحالية كما هي."));
                break;
            case PROFILE:
                title(I18n.t("يدير سِتر ملف العمل فقط"));
                paragraph(I18n.t("تحتاج حماية إعدادات الحجب إلى إدارة الجهاز بالكامل. صلاحيات سِتر الحالية تقتصر على ملف العمل."));
                break;
            case NO_VISIBLE_OWNER:
                title(I18n.t("تجهيز هذا الهاتف"));
                paragraph(I18n.t("لم يظهر مدير يمكنه نقل الإدارة من الهاتف. يفحص مساعد سِتر على ويندوز إمكانية التفعيل دون مسح بياناتك."));
                android.content.pm.ActivityInfo beta = phoneOption(app, "PhoneActivationActivity");
                if (beta != null) action(beta.loadLabel(app.getPackageManager()).toString(), true,
                        () -> openPhoneOption(app, beta));
                action(app.getString(R.string.guide_windows),beta == null,() -> windowsGuide(app,reopen));
                android.content.pm.ActivityInfo lab = phoneOption(app, "PhoneLabActivity");
                if (lab != null) action(lab.loadLabel(app.getPackageManager()).toString(), false,
                        () -> openPhoneOption(app, lab));
                paragraph(I18n.t("إذا كان للهاتف مدير لم يظهر هنا، فاطلب منه بدء النقل إن كان يدعمه."));
                action(I18n.t("إعادة فحص الملكية"),false,reopen);
                break;
            case OTHER:
                title(I18n.t("يتولى تطبيق آخر إدارة الجهاز"));
                paragraph(I18n.t("يمكن للمدير الحالي وحده بدء النقل إذا كان يدعمه ويتحقّق من توقيع سِتر. طابق اسم المكوّن وبصمة الشهادة مع مدير الجهاز قبل الموافقة."));
                identity();
                action(I18n.t("إعادة فحص الملكية"),false,reopen);
                break;
            default:
                title(I18n.t("تعذّر التحقق من سِتر أو إدارة الجهاز"));
                paragraph(I18n.t("تأكّد من تثبيت النسخة الأصلية الموقّعة وتوفّر خدمات إدارة الجهاز، ثم أعد المحاولة."));
        }
        if (role != EnrollmentIdentity.Manager.UNVERIFIED) {
            title(I18n.t("هل تُعدّ جهازًا آخر؟"));
            paragraph(I18n.t("أنشئ الرمز هنا وامسحه بكاميرا الجهاز الجديد أثناء إعداده لأول مرة. يلزم رابط مباشر للنسخة الموقّعة وأن يقبل أندرويد سِتر مديرًا للجهاز. لن تتغيّر إدارة هذا الهاتف."));
            action(I18n.t("إعداد رمز QR لجهاز جديد"),false,
                    () -> app.startActivity(new Intent(app,QrSetupActivity.class)));
        }
        ui.showDialog(dialog);
    }
}
