package app.sitr.local;

import static app.sitr.local.SitrViews.*;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.os.Build;
import android.os.Bundle;
import android.os.UserManager;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

/** A launcher shortcut or PC guide link selects instructions only. No remote settings commands. */
public final class ConnectionActivity extends LocalizedActivity {
    private enum Page { ALL, ABOUT, USB, WIFI }
    private Page page;
    private SitrViews ui;
    private LinearLayout body;
    private int blocked = -1;

    private static Page destination(Intent request) {
        if (request == null || request.getSelector() != null || request.getType() != null) return null;
        String data = request.getDataString();
        if (Intent.ACTION_MAIN.equals(request.getAction()) && data == null) return Page.ALL;
        if (!Intent.ACTION_VIEW.equals(request.getAction()) || data == null) return null;
        return switch (data) {
            case "sitr://setup/about" -> Page.ABOUT;
            case "sitr://setup/usb" -> Page.USB;
            case "sitr://setup/wifi" -> Page.WIFI;
            default -> null;
        };
    }

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        page = destination(getIntent());
        if (page == null) { finish(); return; }
        ui = new SitrViews(this);
        ScrollView scroll = new ScrollView(this);
        scroll.setLayoutDirection(I18n.layoutDirection());
        int side = Math.max(ui.dp(16), (getResources().getDisplayMetrics().widthPixels - ui.dp(490)) / 2);
        scroll.setPadding(side, ui.dp(10), side, ui.dp(20));
        scroll.setOnApplyWindowInsetsListener((v, i) -> {
            v.setPadding(side + i.getSystemWindowInsetLeft(), ui.dp(10) + i.getSystemWindowInsetTop(),
                    side + i.getSystemWindowInsetRight(), ui.dp(20) + i.getSystemWindowInsetBottom());
            return i;
        });
        body = ui.layout(false);
        body.setGravity(Gravity.TOP | Gravity.START);
        scroll.addView(body);
        setContentView(scroll);
    }

    @Override protected void onResume() {
        super.onResume();
        if (!isFinishing() && blocked != blocker(this)) render();
    }

    private void render() {
        body.removeAllViews();
        LinearLayout header = ui.layout(true);
        ui.add(body, header, 0);
        TextView title = ui.text(header, getString(R.string.connection_shortcut), 22, INK, true, 0);
        title.setLayoutParams(new LinearLayout.LayoutParams(0, -2, 1));
        title.setAccessibilityHeading(true);
        Button close = ui.button(header, I18n.t("إغلاق"), Color.TRANSPARENT, GREEN, this::finish);
        close.setLayoutParams(new LinearLayout.LayoutParams(-2, -2));
        blocked = blocker(this);
        if (blocked != 0) {
            ui.text(body, getString(blocked), 16, INK, false, 12);
            return;
        }
        ui.text(body, I18n.t("استخدم حاسوبًا تثق به فقط. أنت من يشغّل التصحيح في إعدادات الهاتف."), 15, MUTED, false, 6);
        if (page == Page.ALL || page == Page.ABOUT) {
            boolean samsung = "samsung".equalsIgnoreCase(Build.MANUFACTURER);
            card(I18n.t("إظهار خيارات المطوّر"), samsung ? R.string.guide_windows_samsung : R.string.guide_windows_build,
                    R.drawable.ic_device, I18n.t("فتح «حول الهاتف»"), Settings.ACTION_DEVICE_INFO_SETTINGS);
        }
        if (page == Page.ALL || page == Page.USB)
            card(I18n.t("تصحيح أخطاء \u2066USB\u2069"), R.string.guide_windows_usb, R.drawable.ic_tune,
                    I18n.t("فتح خيارات المطوّر"), Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS);
        if (page == Page.ALL || page == Page.WIFI) {
            if (supportsWireless(this))
                card(I18n.t("التصحيح اللاسلكي"), R.string.guide_windows_wifi, R.drawable.ic_wireless,
                        I18n.t("فتح خيارات المطوّر"), Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS);
            else if (page == Page.WIFI)
                ui.text(body, I18n.t("يتطلب الاتصال اللاسلكي أندرويد ١١ أو أحدث ودعم الواي فاي. جرّب الكابل."), 16, INK, false, 14);
        }
        if (page != Page.ALL)
            ui.button(body, I18n.t("عرض جميع خطوات الاتصال"), FAINT, GREEN, () -> { page = Page.ALL; render(); });
        ui.text(body, I18n.t("عند الانتهاء تأكّد من إيقاف التصحيح. إن اتصلت لاسلكيًا فاختر «نسيان» للحاسوب."), 15, MUTED, false, 14);
    }

    private void card(String title, int description, int icon, String label, String action) {
        LinearLayout area = ui.card(body, SURFACE);
        TextView heading = ui.text(area, title, 18, INK, true, 0);
        heading.setAccessibilityHeading(true);
        heading.setCompoundDrawablesRelative(ui.symbol(icon, ui.tint(GREEN), 22), null, null, null);
        heading.setCompoundDrawablePadding(ui.dp(9));
        ui.text(area, getString(description), 16, MUTED, false, 8);
        Button button = ui.button(area, label, GREEN, Color.WHITE, () -> {
            if (blocker(this) != 0) render();
            else openSettings(this, action);
        });
        button.setContentDescription(label + (I18n.rtl() ? "، " : ", ") + title);
    }

    static boolean supportsWireless(Context context) {
        return Build.VERSION.SDK_INT >= 30 &&
                context.getPackageManager().hasSystemFeature(PackageManager.FEATURE_WIFI);
    }

    static int blocker(Context context) {
        UserManager users = context.getSystemService(UserManager.class);
        try {
            if (Build.VERSION.SDK_INT >= 30 && users != null && users.isManagedProfile())
                return R.string.guide_windows_profile;
            if (users == null || users.hasUserRestriction(UserManager.DISALLOW_DEBUGGING_FEATURES))
                return R.string.guide_windows_restricted;
        } catch (SecurityException unavailable) {
            return R.string.guide_windows_restricted;
        }
        return 0;
    }

    // Build number and both debugging switches require user interaction inside Settings.
    // Start a fresh, fixed Android intent. Never relay a caller's intent, data or extras.
    static boolean openSettings(Activity activity, String action) {
        if (!Settings.ACTION_DEVICE_INFO_SETTINGS.equals(action) &&
                !Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS.equals(action) &&
                !Settings.ACTION_WIFI_SETTINGS.equals(action)) return false;
        try {
            activity.startActivity(new Intent(action));
            return true;
        } catch (ActivityNotFoundException | SecurityException unavailable) {
            Toast.makeText(activity, I18n.t("تعذّر فتح الصفحة. افتح الضبط واتبع الخطوات يدويًا."), Toast.LENGTH_LONG).show();
            return false;
        }
    }
}
