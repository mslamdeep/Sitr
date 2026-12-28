package app.sitr.local;

import android.app.admin.DevicePolicyManager;

/** Ownership is checked separately from the optional PIN and filtering setup. */
public final class ComplianceActivity extends ProvisioningStep {
    @Override String stage() { return I18n.t("الخطوة ٢ من ٢  ·  نتيجة التعيين"); }
    @Override String detailHeading() { return I18n.t("بعد إكمال إعداد أندرويد"); }

    @Override String unavailableReason() {
        return I18n.t("تعذّر التحقق من طلب أندرويد أو توقيع سِتر أو صلاحية مالك الجهاز. لم يوافق سِتر على إتمام الإعداد.");
    }

    @Override boolean permitted() {
        return getIntent() != null
                && DevicePolicyManager.ACTION_ADMIN_POLICY_COMPLIANCE.equals(getIntent().getAction())
                && EnrollmentIdentity.trustedSelf(this)
                && new Policy(this).isOwner();
    }

    @Override void render() {
        page(I18n.t("أصبح سِتر مالك الجهاز"),
                I18n.t("تأكّد سِتر من تعيينه مالكًا للجهاز في أندرويد. المتابعة تؤكّد هذا التعيين فقط."),
                I18n.t("افتح سِتر وأنشئ رمز الحماية واحفظه في مكان آمن. شغّل الحجب واختبر الشبكة قبل قفل إعدادات النظام."),
                I18n.t("لن تغيّر المتابعة إعدادات \u2066DNS\u2069 أو تشغّل \u2066VPN\u2069 أو تنشئ رمز حماية تلقائيًا."),
                I18n.t("فهمت، متابعة إعداد أندرويد"));
    }

    @Override void approve() {
        Enrollment.completedSetup(this);
        setResult(RESULT_OK);
        finish();
    }
}
