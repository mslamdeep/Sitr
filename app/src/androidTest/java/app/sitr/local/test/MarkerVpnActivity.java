package app.sitr.local.test;

import static app.sitr.local.test.RouteLabChecks.ltr;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.net.DnsResolver;
import android.net.VpnService;
import android.os.Build;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.net.InetAddress;
import java.util.List;

/** Standalone, manually started fixture in the test APK only. */
public final class MarkerVpnActivity extends Activity {
    static boolean labDevice() {
        return "ranchu".equals(Build.HARDWARE) || "goldfish".equals(Build.HARDWARE)
                || Build.PRODUCT.startsWith("sdk_") || Build.PRODUCT.startsWith("aosp_cf_");
    }

    private static final String ROUTES = "اختبار مسارات الشبكة";
    private static final String CLOSE = "إغلاق";
    private static final int GREEN = 0xff086b54;
    private int ink, muted, accent, surface, faint, warning;
    private TextView status;
    private Button start, stop, check;
    private final Runnable refresh = new Runnable() {
        @Override public void run() {
            long left = MarkerVpnService.until - SystemClock.elapsedRealtime();
            boolean running = left > 0 && labDevice();
            enable(start, !running && labDevice());
            enable(stop, running);
            enable(check, running);
            String summary = (running ? "الاتصال المؤقت يعمل. المتبقي " + (left + 999) / 1000 + " ثانية"
                    : "الاتصال المؤقت متوقف")
                    + "\nردود الاختبار   " + ltr("A " + MarkerVpnService.v4)
                    + "   ·   " + ltr("AAAA " + MarkerVpnService.v6)
                    + "\nالحزم " + MarkerVpnService.packets + "   ·   الردود " + MarkerVpnService.replies;
            if (!summary.contentEquals(status.getText())) status.setText(summary);
            status.postDelayed(this, 500);
        }
    };

    @Override protected void onCreate(Bundle state) {
        boolean night = (getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
        setTheme(night ? android.R.style.Theme_Material_NoActionBar
                : android.R.style.Theme_Material_Light_NoActionBar);
        super.onCreate(state);
        ink = night ? 0xffeef7f3 : 0xff103830;
        muted = night ? 0xffb6cec6 : 0xff49635c;
        accent = night ? 0xff94eac7 : GREEN;
        surface = night ? 0xff142e29 : Color.WHITE;
        faint = night ? 0xff23453b : 0xffe5f1e9;
        warning = night ? 0xffffc68f : 0xff854320;
        ScrollView scroll = new ScrollView(this);
        scroll.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        int background=night ? 0xff0b201d : 0xfff5f6f2;
        scroll.setBackgroundColor(background);
        scroll.setFillViewport(true);
        scroll.setOnApplyWindowInsetsListener((v, insets) -> {
            v.setPadding(insets.getSystemWindowInsetLeft(), insets.getSystemWindowInsetTop(),
                    insets.getSystemWindowInsetRight(), insets.getSystemWindowInsetBottom());
            return insets;
        });
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        int edge = Math.max(dp(16), (getResources().getDisplayMetrics().widthPixels - dp(540)) / 2);
        body.setPadding(edge, dp(18), edge, dp(28));
        scroll.addView(body, -1, -2);
        line(body, "سِتر  ·  للاختبار فقط", 15, accent, true, 0);
        line(body, "مختبر الشبكة", 26, ink, true, 3).setAccessibilityHeading(true);
        line(body, labDevice() ? "استخدم محاكيًا خاليًا من البيانات الشخصية. هذه الشاشة لا تفعّل الحماية."
                : "الاختبارات معطّلة على هذا الجهاز. استخدم محاكي أندرويد خاليًا من البيانات.",
                15, labDevice() ? muted : warning, false, 5);

        LinearLayout routesPanel = card(body, surface);
        line(routesPanel, "فحص الشبكة الحالية", 19, ink, true, 0).setAccessibilityHeading(true);
        line(routesPanel, "افحص الاتصال ومسارات " + ltr("DNS") + ". لا تحتاج إلى تشغيل الاتصال المؤقت.",
                15, muted, false, 6);
        Button routes = button(routesPanel, ROUTES, true);
        routes.setOnClickListener(v -> {
            if (!labDevice()) return;
            show(new AlertDialog.Builder(this).setTitle(ROUTES)
                    .setMessage("سيفحص المختبر الاتصال بخدمة " + ltr("Google") + " بحثًا عن استجابة "
                            + ltr("HTTP 204") + "، ويختبر استعلام النطاق الآمن " + ltr("badexample.com")
                            + " لدى " + ltr("8.8.8.8") + " عبر " + ltr("UDP") + " و" + ltr("TCP")
                            + " و" + ltr("TLS") + " و" + ltr("HTTPS") + ".\n\n"
                            + "قد ترى " + ltr("Google") + " عنوان الشبكة للمحاكي. لن يفتح المختبر أي عنوان يَرِد في الإجابة.")
                    .setPositiveButton("بدء الاختبار", (dialog, which) -> checkRoutes(routes))
                    .setNegativeButton("إلغاء", null).create());
        });
        Button web = button(routesPanel, "اختبار المتصفح المدمج", false);
        web.setOnClickListener(v -> {
            if (!labDevice()) return;
            show(new AlertDialog.Builder(this).setTitle("اختبار المتصفح المدمج")
                    .setMessage("سيرسل المتصفح المدمج " + ltr("WebView") + " استعلامًا واحدًا عن النطاق الآمن "
                            + ltr("badexample.com") + " إلى " + ltr("Google Public DNS") + " عبر "
                            + ltr("HTTPS") + " ويعرض الرد كما ورد.\n\n"
                            + "سترى " + ltr("Google") + " عنوان الشبكة للمحاكي. لن يفتح المختبر أي عنوان يَرِد في الإجابة.")
                    .setPositiveButton("بدء الاختبار", (d, which) -> webControl())
                    .setNegativeButton("إلغاء", null).create());
        });

        LinearLayout vpn = card(body, surface);
        line(vpn, "خيار إضافي للمحاكي", 14, accent, true, 0);
        line(vpn, "اتصال " + ltr("VPN") + " مؤقت", 19, ink, true, 3).setAccessibilityHeading(true);
        line(vpn, "قد يحلّ محل اتصالك الحالي ويعطّل فتح المواقع. يتوقف تلقائيًا بعد ١٨٠ ثانية.",
                15, warning, true, 6);
        line(vpn, "يمرّ عبره عنوان " + ltr("DNS") + " التجريبي فقط. يوفّر عنوان خادم الحجب وردودًا محلية لـ"
                + ltr("example.org") + " و" + ltr("badexample.com") + ". يعيد الخطأ " + ltr("SERVFAIL")
                + " لباقي النطاقات.", 15, muted, false, 7);
        status = line(vpn, "", 15, ink, false, 12);
        status.setBackground(shape(faint, 13));
        status.setPadding(dp(12), dp(9), dp(12), dp(9));
        start = button(vpn, "تشغيل الاتصال المؤقت", false);
        start.setOnClickListener(v -> {
            if (!labDevice()) return;
            Intent consent = VpnService.prepare(this);
            if (consent != null) startActivityForResult(consent, 27);
            else startTest();
        });
        stop = button(vpn, "إيقاف الاتصال المؤقت", false);
        stop.setOnClickListener(v -> {
            if (labDevice() && MarkerVpnService.until > 0) {
                startService(new Intent(this, MarkerVpnService.class).setAction(MarkerVpnService.STOP));
            }
        });
        check = button(vpn, "اختبار " + ltr("DNS") + " في النظام", false);
        TextView result = line(vpn, "", 15, ink, false, 9);
        result.setVisibility(View.GONE);
        result.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        check.setOnClickListener(v -> {
            if (!labDevice() || MarkerVpnService.until <= SystemClock.elapsedRealtime()) return;
            result.setVisibility(View.VISIBLE);
            result.setText("جارٍ فحص " + ltr("example.org") + "…");
            DnsResolver.getInstance().query(null, "example.org", DnsResolver.TYPE_A,
                    DnsResolver.FLAG_NO_CACHE_LOOKUP | DnsResolver.FLAG_NO_CACHE_STORE,
                    getMainExecutor(), null, new DnsResolver.Callback<List<InetAddress>>() {
                        @Override public void onAnswer(List<InetAddress> answers, int rcode) {
                            result.setText(answers.isEmpty() ? "لم يَرِد عنوان. رمز الرد " + ltr("rcode " + rcode) :
                                    "أول عنوان في الرد  " + ltr(answers.get(0).getHostAddress()));
                        }
                        @Override public void onError(DnsResolver.DnsException err) {
                            result.setText("تعذّر الاستعلام. رمز الخطأ " + err.code);
                        }
                    });
        });
        setContentView(scroll);
        scroll.post(() -> {
            if (isFinishing() || isDestroyed() || !scroll.isAttachedToWindow()) return;
            if (Build.VERSION.SDK_INT >= 30) {
                android.view.WindowInsetsController controller=scroll.getWindowInsetsController();
                int icons=android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                        | android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
                if (controller != null) controller.setSystemBarsAppearance(night ? 0 : icons,icons);
            } else {
                getWindow().setStatusBarColor(background);
                getWindow().setNavigationBarColor(background);
                getWindow().getDecorView().setSystemUiVisibility(night ? 0 :
                        View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
            }
        });
    }

    private void checkRoutes(Button routes) {
        if (!labDevice() || !routes.isEnabled()) return;
        enable(routes, false);
        routes.setText("جارٍ اختبار المسارات…");
        new Thread(() -> {
            String answer = RouteLabChecks.run();
            runOnUiThread(() -> {
                if (isDestroyed() || isFinishing()) return;
                enable(routes, true);
                routes.setText(ROUTES);
                show(new AlertDialog.Builder(this).setTitle("نتائج اختبار المسارات")
                        .setMessage(answer).setPositiveButton(CLOSE, null).create());
            });
        }, "SitrLabRoutes").start();
    }

    // Manual control for the browser engine only. No scripts, arbitrary URLs,
    // TLS exceptions or changes to browser or system resolver preferences.
    private void webControl() {
        final String control = "https://dns.google/resolve?name=badexample.com&type=A";
        FrameLayout content = new FrameLayout(this);
        content.setMinimumHeight(dp(120));
        android.webkit.WebView view = new android.webkit.WebView(this);
        content.addView(view, -1, -1);
        TextView failure = new TextView(this);
        failure.setVisibility(View.GONE);
        failure.setTextDirection(View.TEXT_DIRECTION_RTL);
        failure.setGravity(Gravity.START);
        failure.setTextSize(16);
        failure.setTextColor(ink);
        failure.setPadding(dp(22), dp(18), dp(22), dp(12));
        content.addView(failure, -1, -2);
        view.getSettings().setAllowFileAccess(false);
        view.getSettings().setAllowContentAccess(false);
        view.getSettings().setBlockNetworkImage(true);
        view.getSettings().setCacheMode(android.webkit.WebSettings.LOAD_NO_CACHE);
        view.setWebViewClient(new android.webkit.WebViewClient() {
            @Override public void onReceivedError(android.webkit.WebView v,
                        android.webkit.WebResourceRequest request, android.webkit.WebResourceError error) {
                if (!request.isForMainFrame()) return;
                v.setVisibility(View.GONE);
                failure.setText("تعذّر تحميل الرد. رمز الخطأ " + ltr("WebView " + error.getErrorCode())
                        + ".\nهذا الخطأ وحده لا يثبت الحجب.");
                failure.setVisibility(View.VISIBLE);
            }
            @Override public boolean shouldOverrideUrlLoading(android.webkit.WebView v,
                        android.webkit.WebResourceRequest request) { return true; }
            @Override public android.webkit.WebResourceResponse shouldInterceptRequest(
                        android.webkit.WebView v, android.webkit.WebResourceRequest request) {
                if (request.isForMainFrame() && control.equals(request.getUrl().toString())) return null;
                return new android.webkit.WebResourceResponse("text/plain","utf-8",null);
            }
        });
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle("رد " + ltr("Google DNS") + " في المتصفح")
                .setView(content).setPositiveButton(CLOSE, null).create();
        dialog.setOnDismissListener(d -> { view.stopLoading(); content.removeView(view); view.destroy(); });
        show(dialog);
        view.loadUrl(control);
    }

    private void show(AlertDialog dialog) {
        if (dialog.getWindow() != null) {
            dialog.getWindow().getDecorView().setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        }
        dialog.show();
        TextView message = dialog.findViewById(android.R.id.message);
        if (message != null) {
            message.setTextDirection(View.TEXT_DIRECTION_RTL);
            message.setGravity(Gravity.START);
            message.setLineSpacing(dp(1), 1.02f);
        }
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setTextColor(accent);
        Button cancel = dialog.getButton(AlertDialog.BUTTON_NEGATIVE);
        if (cancel != null) cancel.setTextColor(muted);
    }

    private int dp(int size) {
        return Math.round(size * getResources().getDisplayMetrics().density);
    }

    private GradientDrawable shape(int color, int radius) {
        GradientDrawable background = new GradientDrawable();
        background.setColor(color);
        background.setCornerRadius(dp(radius));
        return background;
    }

    private void add(LinearLayout parent, View child, int gap) {
        LinearLayout.LayoutParams layout = new LinearLayout.LayoutParams(-1, -2);
        layout.topMargin = dp(gap);
        parent.addView(child, layout);
    }

    private LinearLayout card(LinearLayout body, int background) {
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setBackground(shape(background, 21));
        panel.setPadding(dp(17), dp(15), dp(17), dp(17));
        add(body, panel, 15);
        return panel;
    }

    private TextView line(LinearLayout body, String value, int sp, int color, boolean bold, int gap) {
        TextView text = new TextView(this);
        text.setText(value);
        text.setTextSize(sp);
        text.setTextColor(color);
        text.setTypeface(bold ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
        text.setGravity(Gravity.START);
        text.setTextDirection(View.TEXT_DIRECTION_RTL);
        text.setLineSpacing(dp(1), 1.02f);
        add(body, text, gap);
        return text;
    }

    private Button button(LinearLayout panel, String label, boolean primary) {
        Button action = new Button(this);
        action.setAllCaps(false);
        action.setText(label);
        action.setTextSize(16);
        action.setTextDirection(View.TEXT_DIRECTION_RTL);
        action.setTypeface(Typeface.DEFAULT_BOLD);
        action.setTextColor(primary ? Color.WHITE : accent);
        action.setPadding(dp(10), dp(9), dp(10), dp(9));
        action.setMinHeight(dp(50));
        action.setBackground(new RippleDrawable(ColorStateList.valueOf(0x3324765c),
                shape(primary ? GREEN : faint, 15), null));
        action.setStateListAnimator(null);
        enable(action, labDevice());
        add(panel, action, 12);
        return action;
    }

    private static void enable(Button action, boolean enabled) {
        action.setEnabled(enabled);
        action.setAlpha(enabled ? 1f : .55f);
    }

    private void startTest() {
        if (labDevice()) startForegroundService(new Intent(this, MarkerVpnService.class)
                .setAction(MarkerVpnService.START));
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request == 27 && result == RESULT_OK) startTest();
    }

    @Override protected void onResume() {
        super.onResume();
        refresh.run();
    }

    @Override protected void onPause() {
        status.removeCallbacks(refresh);
        super.onPause();
    }
}
