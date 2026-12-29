package app.sitr.local;

import static app.sitr.local.SitrViews.*;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.DisplayCutout;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import com.google.zxing.common.BitMatrix;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.security.MessageDigest;
import java.util.concurrent.TimeUnit;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLException;

/** Read-only code display on a second device. No provisioning or reset is initiated here. */
public final class QrSetupActivity extends LocalizedActivity {
    private static final int TIME_LIMIT_MS = 25_000;
    private static final String UNTRUSTED =
            "تعذّر التحقق من توقيع سِتر أو هوية مدير الجهاز. لا يمكن إنشاء رمز بهذه النسخة.";
    private static final String WAITING = "لم نفحص الرابط بعد. يبدأ التنزيل بعد موافقتك فقط.";
    private static final String RESUME_LINK = "resume_link_step";
    private final Handler main = new Handler(Looper.getMainLooper());
    private ScrollView page;
    private EditText address;
    private Button check, cancelCheck;
    private TextView status;
    private CodeView code;
    private LinearLayout scanArea;
    private volatile Download current;
    private AlertDialog confirm;

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        SitrViews ui = new SitrViews(this);
        page = new ScrollView(this);
        page.setLayoutDirection(I18n.layoutDirection());
        page.setOnApplyWindowInsetsListener((v, insets) -> {
            DisplayCutout cutout = insets.getDisplayCutout();
            v.setPadding(Math.max(insets.getSystemWindowInsetLeft(), cutout == null ? 0 : cutout.getSafeInsetLeft()),
                    Math.max(insets.getSystemWindowInsetTop(), cutout == null ? 0 : cutout.getSafeInsetTop()),
                    Math.max(insets.getSystemWindowInsetRight(), cutout == null ? 0 : cutout.getSafeInsetRight()),
                    Math.max(insets.getSystemWindowInsetBottom(), cutout == null ? 0 : cutout.getSafeInsetBottom()));
            return insets;
        });
        LinearLayout body = ui.layout(false);
        body.setGravity(Gravity.TOP | Gravity.START);
        int edge = Math.max(ui.dp(16), (getResources().getDisplayMetrics().widthPixels - ui.dp(540)) / 2);
        body.setPadding(edge, ui.dp(8), edge, ui.dp(32));
        page.addView(body, new ScrollView.LayoutParams(-1, -2));

        ui.text(body, I18n.t("رمز \u2066QR\u2069 لجهاز جديد"), 25, INK, true, 8).setAccessibilityHeading(true);
        ui.text(body, I18n.t("اعرض الرمز هنا وامسحه بالهاتف الجديد أثناء إعداده لأول مرة. ستبقى إعدادات هذا الهاتف كما هي."), 15, MUTED, false, 5);

        LinearLayout caution = ui.card(body, FAINT);
        step(ui, caution, I18n.t("١"), I18n.t("تأكّد من صلاحية التسجيل"));
        ui.text(caution, I18n.t("استخدم جهاز اختبار خاليًا من البيانات بموافقة مالكه على الإدارة الكاملة. لا تُعِد ضبط هاتفك الشخصي."), 15, INK, false, 8);
        ui.text(caution, I18n.t("تمنع \u2066Google\u2069 التسجيل المؤسسي بمدير غير معتمد. لم نتأكّد من اعتماد سِتر. تحقّق من ذلك قبل قراءة الرمز."), 15, 0xff854320, true, 9);
        ui.text(caution, I18n.t("على سامسونج، استخدم معالج إعداد أندرويد. يتطلّب \u2066Knox Mobile Enrollment\u2069 رمزًا منفصلًا من المؤسسة."), 14, MUTED, false, 8);

        boolean trusted = EnrollmentIdentity.trustedSelf(this);
        LinearLayout source = ui.card(body, SURFACE);
        step(ui, source, I18n.t("٢"), I18n.t("جهّز رابط التثبيت"));
        String version = installedVersion();
        ui.text(source, version.isEmpty() ? I18n.t("يلزم تطابق ملف التثبيت بالكامل")
                : I18n.t("الإصدار المثبّت  \u2066") + version + "\u2069", 14, GREEN, true, 8);
        ui.text(source, I18n.t("استخدم رابط إصدار سِتر الرسمي على \u2066GitHub\u2069 أو رابط \u2066HTTPS\u2069 مباشرًا لملف \u2066.apk\u2069 نفسه المثبّت هنا، دون تسجيل دخول."), 15, INK, false, 6);
        ui.text(source, I18n.t("لا يرفع سِتر أي ملف. يرى الرابط كل من يقرأ الرمز، فلا تضع فيه بيانات شخصية أو رموز دخول."), 14, MUTED, false, 7);
        TextView label = ui.text(source, I18n.t("رابط التنزيل المباشر"), 14, INK, true, 14);
        address = new EditText(this);
        address.setId(View.generateViewId());
        label.setLabelFor(address.getId());
        address.setHint("https://…/sitr.apk");
        address.setHintTextColor(ui.tint(MUTED));
        address.setTextColor(ui.tint(INK));
        GradientDrawable field = ui.shape(ui.fill(SURFACE), 13);
        field.setStroke(ui.dp(1), new ColorStateList(
                new int[][] { {android.R.attr.state_focused}, {} },
                new int[] {ui.tint(GREEN), ui.tint(MUTED)}));
        address.setBackground(field);
        address.setPadding(ui.dp(12), ui.dp(10), ui.dp(12), ui.dp(10));
        address.setTextSize(16);
        address.setMinHeight(ui.dp(50));
        address.setLayoutDirection(View.LAYOUT_DIRECTION_LTR);
        address.setTextDirection(View.TEXT_DIRECTION_LTR);
        address.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        address.setSingleLine(true);
        address.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI
                | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        address.setImeOptions(EditorInfo.IME_ACTION_DONE | EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        address.setSaveEnabled(false);
        address.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        if (trusted && savedInstanceState == null) {
            boolean debuggable = (getApplicationInfo().flags & ApplicationInfo.FLAG_DEBUGGABLE) != 0;
            address.setText(QrPayload.publishedApk(version, debuggable));
        }
        ui.add(source, address, 5);
        int contrast = Color.luminance(GREEN) > 0.179f ? Color.BLACK : Color.WHITE;
        check = ui.button(source, I18n.t("مراجعة الرابط"), GREEN, contrast, this::review);
        check.setFilterTouchesWhenObscured(true);
        check.setEnabled(trusted);
        address.setEnabled(trusted);
        cancelCheck = ui.button(source, I18n.t("إيقاف التحقق"), FAINT, GREEN,
                () -> abort(I18n.t("توقّف التحقق. لم يصدر رمز.")));
        cancelCheck.setVisibility(View.GONE);
        status = ui.text(source, trusted ? I18n.t(WAITING) : I18n.t(UNTRUSTED), 14, INK, false, 10);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        if (trusted && savedInstanceState != null && savedInstanceState.getBoolean(RESUME_LINK)) {
            status.setText(I18n.t("أعد لصق الرابط للتحقّق منه. لم نحفظ الرابط أو الرمز."));
            reveal(source);
        }

        boolean wide = getResources().getConfiguration().screenWidthDp >= 600;
        scanArea = ui.layout(wide);
        scanArea.setGravity(Gravity.TOP | Gravity.START);
        ui.add(body, scanArea, 12);
        code = new CodeView(this);
        ui.add(scanArea, code, 0);
        page.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) ->
                code.fitHeight(v.getHeight() - v.getPaddingTop() - v.getPaddingBottom()));
        LinearLayout scanHelp = ui.card(scanArea, SURFACE);
        if (wide) {
            code.setLayoutParams(new LinearLayout.LayoutParams(0, -2, 1f));
            LinearLayout.LayoutParams help = new LinearLayout.LayoutParams(0, -2, 1f);
            help.setMarginStart(ui.dp(12));
            scanHelp.setLayoutParams(help);
        }
        step(ui, scanHelp, I18n.t("٣"), I18n.t("امسح الرمز بالهاتف الجديد"));
        ui.text(scanHelp, I18n.t("على شاشة الترحيب، اضغط ٦ مرات في الموضع نفسه. اتصل بالواي فاي عند الطلب ووجّه الكاميرا إلى الرمز."), 15, INK, false, 8);
        GuideTarget.add(ui, scanHelp, I18n.t("مرحبًا  ·  ٦ نقرات"), false);
        ui.text(scanHelp, I18n.t("يطلب الرمز إبقاء تطبيقات النظام مفعّلة. يختلف دعم هذا الطلب حسب الجهاز."), 14, MUTED, false, 10);
        ui.text(scanHelp, I18n.t("لا تستبدل الملف على الخادم. إذا تغيّر، قد يطلب أندرويد مسح بيانات جهاز الاختبار."), 15, 0xff854320, true, 12);
        ui.text(scanHelp, I18n.t("تأكّد أن طلب الإدارة الكاملة باسم سِتر. إذا منع أندرويد التثبيت، توقّف وراجع مسؤول المؤسسة."), 15, INK, false, 8);
        ui.text(scanHelp, I18n.t("بعد الإعداد، افتح سِتر وأنشئ رمز الحماية ثم شغّل الحجب وافحصه."), 15, GREEN, true, 8);
        showCode(null);
        ui.button(body, I18n.t("إغلاق"), FAINT, GREEN, this::finish);
        address.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable text) {
                if (current == null) {
                    showCode(null);
                    status.setText(trusted ? I18n.t(WAITING) : I18n.t(UNTRUSTED));
                }
            }
        });
        setContentView(page);
    }

    private static void step(SitrViews ui, LinearLayout parent, String number, String title) {
        LinearLayout row = ui.layout(true);
        ui.add(parent, row, 0);
        TextView badge = ui.text(row, number, 16, INK, true, 0);
        badge.setLayoutParams(new LinearLayout.LayoutParams(-2, -2));
        badge.setMinHeight(ui.dp(32));
        badge.setMinWidth(ui.dp(32));
        badge.setGravity(Gravity.CENTER);
        badge.setBackground(ui.shape(MINT, 16));
        badge.setTextColor(INK);
        badge.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        TextView heading = ui.text(row, title, 18, INK, true, 0);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, -2, 1f);
        params.setMarginStart(ui.dp(10));
        heading.setLayoutParams(params);
        heading.setAccessibilityHeading(true);
        heading.setContentDescription(I18n.t("الخطوة ") + number + I18n.t(" من ٣، ") + title);
    }

    @SuppressWarnings("deprecation")
    private String installedVersion() {
        try {
            String version = getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
            if (version != null) return version;
        } catch (PackageManager.NameNotFoundException ignored) {}
        return "";
    }

    private void showCode(BitMatrix matrix) {
        code.show(matrix);
        scanArea.setVisibility(matrix == null ? View.GONE : View.VISIBLE);
        if (matrix != null) reveal(scanArea);
    }

    // Wait until the hidden section has real coordinates before positioning the scanner.
    private void reveal(View section) {
        section.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
            @Override public void onLayoutChange(View v, int l, int t, int r, int b,
                                                 int oldL, int oldT, int oldR, int oldB) {
                v.removeOnLayoutChangeListener(this);
                if (v.getVisibility() == View.VISIBLE) page.scrollTo(0, t);
            }
        });
    }

    private void review() {
        if (current != null || (confirm != null && confirm.isShowing())) return;
        showCode(null);
        if (!EnrollmentIdentity.trustedSelf(this)) {
            status.setText(I18n.t(UNTRUSTED));
            return;
        }
        URI url;
        try { url = QrPayload.publicApk(address.getText().toString().trim()); }
        catch (IllegalArgumentException invalid) {
            status.setText(R.string.public_apk_link);
            return;
        }
        getSystemService(InputMethodManager.class).hideSoftInputFromWindow(address.getWindowToken(), 0);
        SitrViews ui=new SitrViews(this);
        ScrollView scroll=new ScrollView(this);
        scroll.setLayoutDirection(I18n.layoutDirection());
        LinearLayout details=ui.layout(false);
        details.setPadding(ui.dp(21),ui.dp(19),ui.dp(21),ui.dp(14));
        scroll.addView(details);
        ui.text(details,I18n.t("هل تسمح بتنزيل الملف للتحقّق منه؟"),20,INK,true,0).setAccessibilityHeading(true);
        boolean github = QrPayload.officialRelease(url);
        String disclosure = github
                ? I18n.t("سيتصل سِتر بموقع \u2066github.com\u2069، ويسمح بتحويل واحد فقط إلى \u2066release-assets.githubusercontent.com\u2069. يرى الخادمان عنوان اتصالك ومسار الملف. يقارن سِتر بصمتَي \u2066SHA-256\u2069 دون حفظ الملف أو تثبيته. يحتوي الرمز على رابط الإصدار العام فقط.")
                : I18n.t("سيتصل سِتر بالخادم \u2066") + url.getHost()
                + I18n.t("\u2069. سيرى الخادم عنوان \u2066IP\u2069 لاتصالك ومسار الملف.")
                + I18n.t("\n\nيقارن سِتر بصمتَي \u2066SHA-256\u2069 للملفين في الذاكرة دون حفظ الملف أو تثبيته. يرفض سِتر إعادة التوجيه.");
        ui.text(details, disclosure + I18n.t("\n\nتطابق الملفين لا يضمن موافقة \u2066Google\u2069 أو نجاح التسجيل."),
                15, INK, false, 10);
        confirm = new AlertDialog.Builder(this).setView(scroll)
                .setNegativeButton(I18n.t("إلغاء"), null)
                .setPositiveButton(I18n.t("تنزيل وفحص"), (dialog, which) -> startCheck(url, github))
                .create();
        if (confirm.getWindow() != null) {
            confirm.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
            confirm.getWindow().getDecorView().setLayoutDirection(I18n.layoutDirection());
        }
        ui.showDialog(confirm);
    }

    private void startCheck(URI url, boolean githubConsent) {
        if (current != null || isFinishing() || isDestroyed()
                || !url.toASCIIString().equals(address.getText().toString().trim())) return;
        address.setEnabled(false);
        check.setEnabled(false);
        cancelCheck.setVisibility(View.VISIBLE);
        status.setText(I18n.t("جارٍ فحص التوقيع ومطابقة الملف…"));
        Download job = new Download(url, githubConsent);
        current = job;
        main.postDelayed(job.timeout, TIME_LIMIT_MS);
        job.start();
    }

    private void complete(Download job, BitMatrix matrix, String message) {
        if (current != job) return;
        current = null;
        main.removeCallbacks(job.timeout);
        address.setEnabled(true);
        check.setEnabled(true);
        cancelCheck.setVisibility(View.GONE);
        status.setText(message);
        showCode(matrix);
    }

    private void abort(String reason) {
        Download job = current;
        if (job == null) return;
        complete(job, null, reason);
        job.cancel();
    }

    private final class Download extends Thread {
        private final URI url;
        private final boolean githubConsent;
        private volatile HttpsURLConnection connection;
        private final Runnable timeout = () -> {
            if (current != this) return;
            complete(this, null, I18n.t("انتهت مهلة التحقق. لم يصدر رمز."));
            cancel();
        };

        Download(URI url, boolean githubConsent) {
            super("Sitr-APK-verification");
            this.url = url;
            this.githubConsent = githubConsent;
        }

        void cancel() {
            interrupt();
            HttpsURLConnection open = connection;
            if (open != null) new Thread(open::disconnect, "Sitr-end-check").start();
        }

        private byte[] readRemote(long length, long deadline) throws Exception {
            try {
                return QrPayload.downloadDigest(url, githubConsent, length, deadline, request -> {
                    if (current != this || isInterrupted()) throw new IOException();
                    HttpsURLConnection remote = (HttpsURLConnection) request.toURL().openConnection();
                    connection = remote;
                    return remote;
                });
            } finally {
                connection = null;
            }
        }

        @Override public void run() {
            long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(TIME_LIMIT_MS);
            String reason = I18n.t(UNTRUSTED);
            try {
                if (!EnrollmentIdentity.trustedSelf(QrSetupActivity.this)) throw new IOException();
                ApplicationInfo app = getApplicationInfo();
                if (app.splitSourceDirs != null && app.splitSourceDirs.length > 0) {
                    reason = I18n.t("هذه النسخة مقسّمة إلى عدة ملفات. يتطلّب الرمز ملف APK واحدًا.");
                    throw new IOException();
                }
                File apk = new File(app.sourceDir);
                long length = apk.length();
                reason = I18n.t("تعذّرت قراءة ملف APK المثبّت. يلزم ملف واحد لا يتجاوز ٦٤ ميغابايت.");
                byte[] local;
                try (InputStream input = new FileInputStream(apk)) {
                    local = QrPayload.digest(input, length, deadline);
                }
                reason = I18n.t("تعذّر تنزيل الملف كاملًا. تحقّق من الشبكة والرابط ثم حاول مجددًا.");
                byte[] download = readRemote(length, deadline);
                reason = I18n.t("لا يطابق الملف نسخة سِتر المثبّتة هنا. لم يصدر رمز.");
                if (!MessageDigest.isEqual(local, download)) throw new IOException();
                reason = I18n.t(UNTRUSTED);
                if (!EnrollmentIdentity.trustedSelf(QrSetupActivity.this)) throw new IOException();
                reason = I18n.t("تعذّر إنشاء الرمز. راجع الرابط وحاول مجددًا.");
                BitMatrix qr = QrPayload.verified(url, local, download);
                main.post(() -> complete(this, qr, I18n.t("تطابقت بصمتا الملفين. الرمز جاهز. لم يبدأ تسجيل الجهاز بعد.")));
            } catch (QrPayload.HostingError rejected) {
                main.post(() -> complete(this, null, rejected.getMessage()));
            } catch (SSLException invalidTls) {
                main.post(() -> complete(this, null, I18n.t("تعذّر تأمين الاتصال بالخادم. راجع شهادة الموقع.")));
            } catch (SocketTimeoutException timedOut) {
                main.post(() -> complete(this, null, I18n.t("لم يستجب الخادم في الوقت المحدد. لم يصدر رمز.")));
            } catch (Exception rejected) {
                String notice = reason;
                main.post(() -> complete(this, null, notice));
            }
        }
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        // Resume at the link step only. Never restore URLs, consent, or stale verification.
        state.putBoolean(RESUME_LINK, address.length() != 0);
        super.onSaveInstanceState(state);
    }

    @Override protected void onStop() {
        if (confirm != null) confirm.dismiss();
        abort(I18n.t("توقّف التحقق عند مغادرة الصفحة. أعده عند الحاجة."));
        if (code.getVisibility() == View.VISIBLE) {
            showCode(null);
            status.setText(I18n.t("أُخفي الرمز عند مغادرة الصفحة. أعد التحقق لعرضه."));
        }
        super.onStop();
    }

    // Paint whole modules on integer pixel boundaries, including ZXing's quiet zone.
    static final class CodeView extends View {
        private final Paint black = new Paint();
        private BitMatrix matrix;
        private int viewport = Integer.MAX_VALUE;

        CodeView(Context context) {
            super(context);
            black.setColor(Color.BLACK);
            black.setAntiAlias(false);
            setForceDarkAllowed(false);
            setBackgroundColor(Color.WHITE);
            setContentDescription(I18n.t("رمز \u2066QR\u2069 لإعداد سِتر على جهاز اختبار جديد"));
        }

        void show(BitMatrix next) {
            matrix = next;
            setVisibility(next == null ? GONE : VISIBLE);
            invalidate();
        }

        void fitHeight(int height) {
            if (height <= 0 || height == viewport) return;
            viewport = height;
            requestLayout();
        }

        @Override protected void onMeasure(int widthSpec, int heightSpec) {
            int width = MeasureSpec.getSize(widthSpec);
            setMeasuredDimension(width, resolveSize(Math.min(width, viewport), heightSpec));
        }

        @Override protected void onDraw(Canvas canvas) {
            if (matrix == null) return;
            int n = matrix.getWidth();
            int scale = Math.min(getWidth(), getHeight()) / n;
            int left = (getWidth() - scale * n) / 2;
            int top = (getHeight() - scale * n) / 2;
            for (int y = 0; y < n; y++) {
                for (int x = 0; x < n; x++) {
                    if (matrix.get(x, y)) canvas.drawRect(left + x * scale, top + y * scale,
                            left + (x + 1) * scale, top + (y + 1) * scale, black);
                }
            }
        }
    }
}
