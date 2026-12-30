package app.sitr.local;

import static app.sitr.local.SitrViews.*;

import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.graphics.Color;
import android.net.ConnectivityManager;
import android.net.NetworkCapabilities;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.UserManager;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

/** A private, resumable walkthrough. Only Android can confirm the actual management role. */
public final class ActivationGuideActivity extends LocalizedActivity {
    static final int REQUEST = 620;
    private static final String PREFS = "activation_guide";
    private static final int CHOOSE = 0, ABOUT = 1, DEBUG = 2, AUTHORIZE = 3, VERIFY = 4;
    private static final String[] POSITION = {"١","٢","٣","٤","٥"};
    private static final String[] LEFT = {"تبقّت ٤ خطوات","تبقّت ٣ خطوات","تبقّت خطوتان",
            "تبقّت خطوة واحدة","الخطوة الأخيرة"};
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable observe = this::observe;
    private SitrViews ui;
    private Policy policy;
    private SharedPreferences progress;
    private LinearLayout body;
    private int step;
    private boolean wireless, opened, samsung, foreground;
    private String guideHint="";

    static void launch(Activity host) {
        host.startActivityForResult(new Intent(host, ActivationGuideActivity.class), REQUEST);
    }

    // Private first-run shortcut. It only preselects an instruction page.
    static void launch(Activity host, boolean wireless) {
        host.startActivityForResult(new Intent(host, ActivationGuideActivity.class)
                .putExtra("wireless", wireless), REQUEST);
    }

    static boolean resumeIfPending(Activity host) {
        SharedPreferences state = host.getSharedPreferences(PREFS, MODE_PRIVATE);
        if (!state.getBoolean("pending", false)) return false;
        if (EnrollmentIdentity.manager(host) != EnrollmentIdentity.Manager.NO_VISIBLE_OWNER) {
            state.edit().clear().apply();
            return false;
        }
        launch(host);
        return true;
    }

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        ui = new SitrViews(this);
        policy = new Policy(this);
        samsung = "samsung".equalsIgnoreCase(Build.MANUFACTURER);
        progress = getSharedPreferences(PREFS, MODE_PRIVATE);
        step = Math.max(CHOOSE, Math.min(VERIFY, progress.getInt("step", CHOOSE)));
        wireless = progress.getBoolean("wireless", false);
        if (saved == null && getIntent().hasExtra("wireless")) {
            wireless = getIntent().getBooleanExtra("wireless", false);
            step = ABOUT;
        }
        if (wireless && !supportsWireless()) {
            wireless = false;
            step = CHOOSE;
        }
        opened = saved != null && saved.getBoolean("opened");
        if (Build.VERSION.SDK_INT >= 33) {
            getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                    android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, this::back);
        }
    }

    @Override protected void onSaveInstanceState(Bundle out) {
        out.putBoolean("opened", opened);
        super.onSaveInstanceState(out);
    }

    @Override protected void onResume() {
        super.onResume();
        foreground = true;
        render();
    }

    @Override protected void onPause() {
        foreground = false;
        handler.removeCallbacks(observe);
        super.onPause();
    }

    @SuppressWarnings("deprecation")
    @Override public void onBackPressed() { back(); }

    private void back() {
        if (step == CHOOSE || blocker() != 0 || (step == ABOUT && getIntent().hasExtra("wireless"))) leave(false);
        else navigate(step - 1);
    }

    private void navigate(int index) {
        opened = false;
        step = index;
        if (step == CHOOSE) wireless = false;
        render();
    }

    private void leave(boolean review) {
        // Closing is deliberate: keep the last page, but don't reopen it on every launch.
        progress.edit().putBoolean("pending", false).apply();
        setResult(review ? RESULT_OK : RESULT_CANCELED);
        finish();
    }

    private boolean redirected() {
        if (isFinishing()) return true;
        EnrollmentIdentity.Manager role = EnrollmentIdentity.manager(this);
        if (role == EnrollmentIdentity.Manager.NO_VISIBLE_OWNER) return false;
        progress.edit().clear().apply();
        if (role == EnrollmentIdentity.Manager.SELF && step >= DEBUG) {
            Toast.makeText(this, wireless ? R.string.guide_windows_forget :
                    R.string.guide_windows_finish, Toast.LENGTH_LONG).show();
        }
        // RESULT_OK asks the caller to re-evaluate the owner. It grants no permission.
        setResult(RESULT_OK);
        finish();
        return true;
    }

    private void observe() {
        if (!foreground || isFinishing()) return;
        try {
            if (policy.isOwner() && redirected()) return;
        } catch (RuntimeException unavailable) {
            if (redirected()) return;
        }
        if (!guideHint.equals(SetupStatus.computerHint())) {
            render();
            return;
        }
        handler.postDelayed(observe, 2500);
    }

    private boolean supportsWireless() {
        return ConnectionActivity.supportsWireless(this);
    }

    private boolean wifiVisible() {
        try {
            ConnectivityManager cm = getSystemService(ConnectivityManager.class);
            NetworkCapabilities caps = cm == null ? null : cm.getNetworkCapabilities(cm.getActiveNetwork());
            return caps != null && caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI);
        } catch (SecurityException denied) { return false; }
    }

    private int blocker() {
        return ConnectionActivity.blocker(this);
    }

    static int accountHint(Activity host) {
        UserManager users = host.getSystemService(UserManager.class);
        try {
            if (users != null && users.getUserProfiles().size() > 1) return R.string.guide_windows_profiles;
        } catch (SecurityException ignored) { }
        return R.string.guide_windows_limit;
    }

    private void settings(String action) {
        if (redirected()) return;
        if (blocker() != 0) { render(); return; }
        // Opening a settings page never completes the step automatically.
        if (ConnectionActivity.openSettings(this, action))
            opened = !Settings.ACTION_WIFI_SETTINGS.equals(action);
    }

    private void render() {
        handler.removeCallbacks(observe);
        if (redirected()) return;
        int obstacle = blocker();
        String hint=SetupStatus.computerHint();
        if (obstacle == 0 && !hint.isEmpty() && !hint.equals(guideHint)) {
            wireless = hint.endsWith("_wifi");
            step = VERIFY;
        }
        guideHint=hint;
        // Store navigation only. Pairing addresses, codes, device identifiers and approvals stay out.
        progress.edit().putInt("step", step).putBoolean("wireless", wireless)
                .putBoolean("pending", true).apply();
        buildPage(obstacle == 0);
        if (obstacle != 0) {
            title(I18n.t("تعذّر التفعيل من هنا"));
            paragraph(obstacle);
            action(I18n.t("مراجعة طرق التفعيل"), true, () -> leave(true));
            return;
        }
        switch (step) {
            case CHOOSE -> choose();
            case ABOUT -> revealDeveloperOptions();
            case DEBUG -> debugging();
            case AUTHORIZE -> authorize();
            case VERIFY -> confirm();
        }
        if (step > CHOOSE) action(I18n.t("السابق"), false, this::back);
        if (foreground) handler.postDelayed(observe, 2500);
    }

    private void choose() {
        title(I18n.t("كيف توصل هاتفك بالكمبيوتر؟"));
        paragraph(R.string.guide_windows_pc);
        ui.text(body, getString(R.string.guide_windows_device, samsung ? I18n.t("سامسونج") : Build.MODEL,
                Build.VERSION.RELEASE), 15, MUTED, true, 10);
        action(I18n.t("التوصيل بالكابل"), true, () -> { wireless = false; navigate(ABOUT); });
        if (supportsWireless()) action(I18n.t("الاتصال لاسلكيًا"), false, () -> {
            wireless = true;
            navigate(ABOUT);
        });
        note(accountHint(this));
        action(I18n.t("طرق التفعيل الأخرى"), false, () -> leave(true));
    }

    private void revealDeveloperOptions() {
        title(I18n.t("أظهر خيارات المطوّر"));
        GuideTarget.add(ui, body, I18n.t("رقم الإصدار"), false);
        paragraph(samsung ? R.string.guide_windows_samsung : R.string.guide_windows_build);
        shortcut(I18n.t("فتح «حول الهاتف»"), Settings.ACTION_DEVICE_INFO_SETTINGS,
                I18n.t("خيارات المطوّر ظاهرة عندي"));
    }

    private void debugging() {
        title(wireless ? I18n.t("جهّز الاتصال اللاسلكي") : I18n.t("اسمح بالاتصال عبر الكابل"));
        GuideTarget.add(ui, body, wireless ? I18n.t("التصحيح اللاسلكي") : I18n.t("تصحيح أخطاء \u2066USB\u2069"), false);
        paragraph(wireless ? R.string.guide_windows_wifi : R.string.guide_windows_usb);
        if (wireless) {
            paragraph(R.string.guide_windows_pair);
            if (!wifiVisible()) action(I18n.t("فتح إعدادات الواي فاي"), false,
                    () -> settings(Settings.ACTION_WIFI_SETTINGS));
        } else if (samsung && Build.VERSION.SDK_INT >= 34) {
            note(R.string.guide_windows_blocker);
        }
        shortcut(I18n.t("فتح خيارات المطوّر"), Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS,
                wireless ? I18n.t("شغّلت التصحيح اللاسلكي") : I18n.t("شغّلت التصحيح"));
    }

    private void shortcut(String label, String page, String confirm) {
        // Android masks ADB_ENABLED and DEVELOPMENT_SETTINGS_ENABLED for third-party apps.
        Runnable show = () -> settings(page);
        Runnable advance = () -> navigate(step + 1);
        action(opened ? confirm : label, true, opened ? advance : show);
        action(opened ? label : confirm, false, opened ? show : advance);
    }

    private void authorize() {
        title(wireless ? I18n.t("أقرِن الكمبيوتر بالهاتف") : I18n.t("وافِق على الكمبيوتر الموثوق"));
        GuideTarget.add(ui, body, wireless ? I18n.t("إقران جهاز برمز QR") : I18n.t("سماح"), false);
        paragraph(wireless ? R.string.guide_windows_code : R.string.guide_windows_usb_check);
        if (wireless) {
            note(R.string.guide_windows_code_tip);
            shortcut(I18n.t("فتح خيارات المطوّر"), Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS,
                    I18n.t("ظهر هاتفي في المساعد"));
        } else {
            action(I18n.t("ظهر هاتفي في المساعد"), true, () -> navigate(VERIFY));
        }
    }

    private void confirm() {
        if (guideHint.isEmpty()) {
            title(I18n.t("بانتظار نتيجة الفحص"));
            GuideTarget.add(ui, body, I18n.t("إعادة الفحص"), true);
            ui.text(body, I18n.t("لم تصل نتيجة حديثة. راجع اتصال الهاتف ثم أعد الفحص من المساعد على الكمبيوتر."),
                    16, INK, false, 14);
        } else if (guideHint.startsWith("guide_blocked")) {
            title(I18n.t("توقّف التفعيل مؤقتًا"));
            GuideTarget.add(ui, body, I18n.t("إعادة الفحص"), true);
            paragraph(R.string.guide_windows_obstacle);
        } else {
            title(I18n.t("اتصل المساعد. راجع نتيجة الفحص على الكمبيوتر."));
            GuideTarget.add(ui, body, I18n.t("تفعيل إدارة سِتر"), true);
            paragraph(R.string.guide_windows_check);
        }
        note(wireless ? R.string.guide_windows_forget : R.string.guide_windows_finish);
        action(I18n.t("إعادة فحص الملكية"), true, () -> {
            if (!redirected()) Toast.makeText(this,
                    I18n.t("لم يؤكّد أندرويد منح الإدارة بعد. راجع نتيجة المساعد."), Toast.LENGTH_LONG).show();
        });
        action(I18n.t("فتح خيارات المطوّر"), false,
                () -> settings(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS));
    }

    private void buildPage(boolean showProgress) {
        Configuration c = getResources().getConfiguration();
        int side = Math.max(ui.dp(c.screenWidthDp < 360 ? 16 : 21),
                (getResources().getDisplayMetrics().widthPixels - ui.dp(490)) / 2);
        ScrollView page = new ScrollView(this);
        page.setLayoutDirection(I18n.layoutDirection());
        page.setPadding(side, ui.dp(8), side, ui.dp(18));
        page.setOnApplyWindowInsetsListener((v,i) -> {
            v.setPadding(side + i.getSystemWindowInsetLeft(), ui.dp(8) + i.getSystemWindowInsetTop(),
                    side + i.getSystemWindowInsetRight(), ui.dp(18) + i.getSystemWindowInsetBottom());
            return i;
        });
        body = ui.layout(false);
        body.setGravity(Gravity.START | Gravity.TOP);
        page.addView(body);
        LinearLayout header = ui.layout(true);
        ui.add(body, header, 0);
        TextView name = ui.text(header, getString(R.string.guide_windows), 17, INK, true, 0);
        name.setLayoutParams(new LinearLayout.LayoutParams(0, -2, 1));
        Button close = ui.button(header, I18n.t("إغلاق"), Color.TRANSPARENT, GREEN, () -> leave(false));
        close.setLayoutParams(new LinearLayout.LayoutParams(-2, -2));
        if (showProgress) {
            LinearLayout progress = ui.layout(true);
            ui.add(body, progress, 6);
            TextView position = ui.text(progress, getString(R.string.guide_windows_step,
                    I18n.t(POSITION[step])), 14, GREEN, true, 0);
            position.setLayoutParams(new LinearLayout.LayoutParams(0, -2, 1));
            TextView remaining = ui.text(progress, I18n.t(LEFT[step]), 14, MUTED, false, 0);
            remaining.setGravity(Gravity.END);
            remaining.setLayoutParams(new LinearLayout.LayoutParams(0, -2, 1));
            LinearLayout track = ui.layout(true);
            ui.add(body, track, 9);
            for (int i=0; i<POSITION.length; i++) {
                View segment = new View(this);
                segment.setBackground(ui.shape(i <= step ? ui.tint(GREEN) :
                        (ui.night ? 0xff34544b : 0xffcedfd5), 3));
                LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, ui.dp(5), 1);
                if (i != 0) p.setMarginStart(ui.dp(6));
                track.addView(segment, p);
            }
        }
        setContentView(page);
    }

    private void title(String label) {
        TextView heading = ui.text(body, label, 23, INK, true, 19);
        heading.setAccessibilityHeading(true);
        heading.setAccessibilityPaneTitle(label);
    }

    private void paragraph(int id) {
        ui.text(body, getString(id), 16, INK, false, 13).setLineSpacing(ui.dp(3), 1.03f);
    }

    private void note(int id) {
        TextView note = ui.text(body, getString(id), 15, INK, false, 14);
        note.setPadding(ui.dp(13),ui.dp(10),ui.dp(13),ui.dp(10));
        note.setBackground(ui.shape(ui.fill(FAINT), 14));
    }

    private void action(String label, boolean primary, Runnable next) {
        ui.button(body, label, primary ? GREEN : Color.TRANSPARENT, primary ? Color.WHITE : GREEN, next);
    }
}
