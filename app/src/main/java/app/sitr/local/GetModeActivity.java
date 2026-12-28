package app.sitr.local;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.admin.DevicePolicyManager;
import android.content.Intent;
import android.graphics.Color;
import android.os.Build;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import java.util.ArrayList;

/** Called by Android's provisioning wizard before it assigns ownership. */
public final class GetModeActivity extends ProvisioningStep {
    // This key was added in API 31. Older wizards may omit it, but honor it if present.
    @SuppressLint("InlinedApi")
    static boolean fullyManagedAllowed(Intent request) {
        if (request == null || !DevicePolicyManager.ACTION_GET_PROVISIONING_MODE.equals(request.getAction())) {
            return false;
        }
        try {
            String key = DevicePolicyManager.EXTRA_PROVISIONING_ALLOWED_PROVISIONING_MODES;
            if (!request.hasExtra(key)) return Build.VERSION.SDK_INT < 31;
            ArrayList<?> modes = request.getIntegerArrayListExtra(key);
            if (modes == null) return false;
            boolean allowed = false;
            for (Object mode : modes) {
                if (!(mode instanceof Integer)) return false;
                if ((Integer) mode == DevicePolicyManager.PROVISIONING_MODE_FULLY_MANAGED_DEVICE) {
                    allowed = true;
                }
            }
            return allowed;
        } catch (RuntimeException malformedExtras) {
            return false;
        }
    }

    @Override boolean permitted() {
        return fullyManagedAllowed(getIntent()) && EnrollmentIdentity.trustedSelf(this);
    }

    @Override String stage() { return I18n.t("الخطوة ١ من ٢  ·  اختيار الإدارة"); }
    @Override String detailHeading() { return I18n.t("ماذا تعني الإدارة الكاملة؟"); }

    @Override String unavailableReason() {
        return fullyManagedAllowed(getIntent())
                ? I18n.t("تعذّر التحقق من نسخة سِتر أو هوية مدير الجهاز. لم يرسل سِتر أي اختيار إلى أندرويد.")
                : I18n.t("لم يوفّر أندرويد خيار إدارة هذا الجهاز بالكامل. لا ينشئ سِتر ملف عمل بديلًا.");
    }

    @Override void render() {
        page(I18n.t("إدارة الجهاز بالكامل"),
                I18n.t("تابع فقط إذا كنت مالك الجهاز أو لديك إذنه بإدارته بالكامل."),
                I18n.t("تسمح الإدارة لسِتر بقفل إعدادات الشبكة ومنع حذفه بالطريقة المعتادة. قد يلزم مسح بيانات الجهاز لإلغاء الإدارة لاحقًا."),
                I18n.t("بعد الموافقة، سيتحقّق سِتر من تعيينه مديرًا. بعد إنهاء الإعداد افتح سِتر لإنشاء رمز الحماية وتشغيل الحجب وفحصه."),
                I18n.t("أوافق على إدارة سِتر للجهاز بالكامل"));
    }

    @Override void approve() {
        Intent selection = new Intent().putExtra(DevicePolicyManager.EXTRA_PROVISIONING_MODE,
                DevicePolicyManager.PROVISIONING_MODE_FULLY_MANAGED_DEVICE);
        setResult(RESULT_OK, selection);
        finish();
    }
}

/** No network, credentials, policies or settings are changed by these wizard pages. */
abstract class ProvisioningStep extends LocalizedActivity {
    abstract boolean permitted();
    abstract String stage();
    abstract String detailHeading();
    abstract String unavailableReason();
    abstract void render();
    abstract void approve();

    @Override protected final void onCreate(Bundle state) {
        super.onCreate(state);
        setResult(RESULT_CANCELED);
        if (valid()) render();
        else unavailable();
    }

    private boolean valid() {
        try {
            return permitted();
        } catch (RuntimeException unavailable) {
            return false;
        }
    }

    private void unavailable() {
        setResult(RESULT_CANCELED);
        page(I18n.t("تعذّر إكمال الإعداد"), unavailableReason(),
                I18n.t("لم يفعّل سِتر الحجب أو قفل الشبكة في هذه الخطوة. إذا منع أندرويد التسجيل، فراجع مسؤول المؤسسة."),
                null, null);
    }

    final void page(String title, String description, String detail, String note, String confirm) {
        SitrViews ui = new SitrViews(this);
        ScrollView scroll = new ScrollView(this);
        scroll.setLayoutDirection(I18n.layoutDirection());
        scroll.setFillViewport(true);
        scroll.setOnApplyWindowInsetsListener((v, insets) -> {
            v.setPadding(insets.getSystemWindowInsetLeft(), insets.getSystemWindowInsetTop(),
                    insets.getSystemWindowInsetRight(), insets.getSystemWindowInsetBottom());
            return insets;
        });
        LinearLayout body = ui.layout(false);
        body.setGravity(Gravity.TOP | Gravity.START);
        int margin = Math.max(ui.dp(18), (getResources().getDisplayMetrics().widthPixels - ui.dp(540)) / 2);
        body.setPadding(margin, ui.dp(18), margin, ui.dp(25));
        scroll.addView(body, new ScrollView.LayoutParams(-1, -2));
        ui.text(body, I18n.t("سِتر  ·  إعداد أندرويد"), 15, SitrViews.GREEN, true, 0);
        LinearLayout heading = ui.card(body, SitrViews.FAINT);
        ui.text(heading, stage(), 14, SitrViews.GREEN, true, 0);
        ui.text(heading, title, 24, SitrViews.INK, true, 4).setAccessibilityHeading(true);
        ui.text(heading, description, 16, SitrViews.INK, false, 7);
        LinearLayout explain = ui.card(body, SitrViews.SURFACE);
        String subtitle = confirm == null ? I18n.t("حالة الحماية") : detailHeading();
        ui.text(explain, subtitle, 17, SitrViews.INK, true, 0).setAccessibilityHeading(true);
        ui.text(explain, detail, 15, SitrViews.INK, false, 6);
        if (note != null) ui.text(explain, note, 15, SitrViews.MUTED, false, 10);
        ui.text(body, I18n.t("إذا ألغيت الإعداد بعد بدئه، فقد يطلب أندرويد مسح بيانات الجهاز. اقرأ رسالة النظام قبل أن تقرّر."),
                15, 0xff854320, true, 15);
        if (confirm != null) {
            int contrast = Color.luminance(SitrViews.GREEN) > 0.179f ? Color.BLACK : Color.WHITE;
            Button next = ui.button(body, confirm, SitrViews.GREEN, contrast, () -> {
                if (isFinishing() || isDestroyed()) return;
                if (!valid()) {
                    unavailable();
                    return;
                }
                approve();
            });
            next.setFilterTouchesWhenObscured(true);
        }
        ui.button(body, I18n.t("العودة إلى معالج الإعداد دون موافقة"), SitrViews.FAINT, SitrViews.GREEN,
                this::finish).setFilterTouchesWhenObscured(true);
        setContentView(scroll);
    }
}
