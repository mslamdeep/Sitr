package app.sitr.local;

import static app.sitr.local.SitrViews.*;

import android.app.Activity;
import android.app.Application;
import android.graphics.Color;
import android.os.Bundle;
import android.os.Process;
import android.text.InputFilter;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/** Local emulator experiment. Neither the credentials nor the authorization survive recreation. */
public final class PhoneLabActivity extends Activity {
    private static final String CLEANUP =
            "من «التصحيح اللاسلكي»، اختر المفتاح المؤقت ضمن الأجهزة المقترنة واضغط «نسيان»، ثم أوقف التصحيح اللاسلكي.";
    private static final String UNAVAILABLE =
            "الاختبار متاح فقط على محاكي اختبار موثوق بلا مالك جهاز، بنسخة سِتر موثّقة.";
    private SitrViews ui;
    private ScrollView page;
    private LinearLayout body;
    private EditText connect, pairing, code;
    private CheckBox approval;
    private PhoneLabSession session;
    private final Runnable expire = () -> result("انتهت مهلة التأكيد. لم يُطلب تعيين مالك للجهاز.", false);

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        ui = new SitrViews(this);
        page = new ScrollView(this);
        page.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        page.setSaveFromParentEnabled(false);
        page.setFilterTouchesWhenObscured(true);
        page.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        page.setImportantForContentCapture(View.IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS);
        page.setOnApplyWindowInsetsListener((v, i) -> {
            v.setPadding(i.getSystemWindowInsetLeft(), i.getSystemWindowInsetTop(),
                    i.getSystemWindowInsetRight(), i.getSystemWindowInsetBottom());
            return i;
        });
        body = ui.layout(false);
        body.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        body.setGravity(Gravity.TOP | Gravity.START);
        page.addOnLayoutChangeListener((v,l,t,r,b,ol,ot,or,ob) -> {
            int edge = Math.max(ui.dp(16), (r - l - ui.dp(520)) / 2);
            body.setPadding(edge, ui.dp(10), edge, ui.dp(24));
        });
        page.addView(body);
        setContentView(page);
        if (getIntent().getExtras() != null || getIntent().getData() != null || !allowed()) {
            screen(UNAVAILABLE);
            back();
            return;
        }
        screen("١ من ٢  ·  اقتران محلي بالمحاكي");
        text("استخدم محاكيًا تملكه بلا حسابات أو بيانات شخصية. يمنح الاقتران سِتر إذن التصحيح على هذا المحاكي فقط.", MUTED);
        text("افتح الإعدادات بجانب سِتر في شاشة منقسمة. من «خيارات المطوّر» افتح «التصحيح اللاسلكي» وشغّله.", INK);
        connect = field("منفذ الاتصال بعد النقطتين في الشاشة الرئيسية", "lab-connect-port", 5);
        text("اختر «إقران الجهاز باستخدام رمز الاقتران». اترك النافذة مفتوحة وأدخل المنفذ الآخر والرمز. لا تكتب عنوان الشبكة.", INK);
        pairing = field("منفذ الاقتران من النافذة", "lab-pairing-port", 5);
        code = field("رمز الاقتران من ٦ أرقام", "lab-pairing-code", 6);
        text("لن يحفظ سِتر الأرقام. تعيين مالك الجهاز يحتاج موافقة أخرى.", MUTED);
        TextView error = text("", 0xff8b3926);
        error.setVisibility(View.GONE);
        error.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        consent("هذا محاكي اختبار خالٍ من الحسابات والبيانات، وأوافق على اقترانه بسِتر.",
                "lab-consent", "اقتران فقط", "lab-pair", () -> pair(error));
    }

    private boolean allowed() {
        return PhoneLabSession.allowed(this) && EnrollmentIdentity.trustedSelf(this);
    }

    private void screen(String title) {
        approval = null;
        body.removeAllViews();
        page.scrollTo(0, 0);
        TextView status = ui.text(body, title, 21, INK, true, 6);
        status.setTextDirection(View.TEXT_DIRECTION_RTL);
        status.setAccessibilityHeading(true);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        status.setContentDescription("lab-status");
    }

    private TextView text(String message, int color) {
        TextView label = ui.text(body, message, 15, color, false, 10);
        label.setTextDirection(View.TEXT_DIRECTION_RTL);
        return label;
    }

    private EditText field(String label, String name, int length) {
        TextView caption = text(label, GREEN);
        EditText field = ui.number(body, "");
        field.setId(View.generateViewId());
        caption.setLabelFor(field.getId());
        field.setContentDescription(name);
        field.setLayoutDirection(View.LAYOUT_DIRECTION_LTR);
        field.setTextDirection(View.TEXT_DIRECTION_LTR);
        field.setFilters(new InputFilter[]{new InputFilter.LengthFilter(length)});
        field.setImeOptions(EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING | EditorInfo.IME_FLAG_NO_EXTRACT_UI
                | (length == 6 ? EditorInfo.IME_ACTION_DONE : EditorInfo.IME_ACTION_NEXT));
        field.setBackground(ui.shape(ui.fill(FAINT), 12));
        return field;
    }

    private void consent(String warning, String checkId, String label, String buttonId, Runnable action) {
        CheckBox check = new CheckBox(this);
        approval = check;
        check.setText(warning);
        check.setTextColor(ui.tint(INK));
        check.setTextSize(15);
        check.setMinHeight(ui.dp(48));
        check.setContentDescription(checkId);
        check.setFilterTouchesWhenObscured(true);
        check.setSaveEnabled(false);
        ui.add(body, check, 12);
        Button next = ui.button(body, label, GREEN, Color.WHITE, () -> {
            if (approval == check && check.isChecked() && hasWindowFocus() && !isFinishing()) action.run();
        });
        next.setContentDescription(buttonId);
        next.setEnabled(false);
        next.setAlpha(0.45f);
        check.setOnCheckedChangeListener((v, checked) -> {
            next.setEnabled(checked);
            next.setAlpha(checked ? 1f : 0.45f);
        });
        back();
    }

    private void back() {
        ui.button(body, "العودة إلى سِتر", FAINT, GREEN, this::finish).setContentDescription("lab-return");
    }

    private void clearInputs() {
        if (code == null) return;
        connect.getText().clear();
        pairing.getText().clear();
        code.getText().clear();
    }

    private static String digits(EditText field) {
        CharSequence input = field.getText();
        StringBuilder ascii = new StringBuilder(input.length());
        for (int i = 0; i < input.length(); i++) {
            int digit = Character.digit(input.charAt(i), 10);
            if (digit < 0) return "";
            ascii.append(digit);
        }
        return ascii.toString();
    }

    private void pair(TextView error) {
        if (session != null || code == null) return;
        int port = Integer.parseInt("0" + digits(connect));
        int pairPort = Integer.parseInt("0" + digits(pairing));
        String pin = digits(code);
        if (port < 1024 || port > 65535 || pairPort < 1024 || pairPort > 65535 || port == pairPort
                || pin.length() != 6) {
            error.setText("أدخل منفذَين مختلفَين من ١٠٢٤ إلى ٦٥٥٣٥ ورمزًا من ٦ أرقام.");
            error.setVisibility(View.VISIBLE);
            return;
        }
        getSystemService(InputMethodManager.class).hideSoftInputFromWindow(code.getWindowToken(), 0);
        clearInputs();
        connect = pairing = code = null;
        if (!allowed()) { result(UNAVAILABLE, false); return; }
        PhoneLabSession current = new PhoneLabSession();
        session = current;
        screen("جارٍ الاقتران فقط…");
        text("اترك نافذة الرمز مفتوحة حتى ينتهي الاقتران.", INK);
        text("إذا غادرت، انسَ المفتاح المؤقت وأوقف التصحيح اللاسلكي.", MUTED);
        back();
        new Thread(() -> {
            boolean paired;
            try { paired = current.pair(port, pairPort, pin); }
            catch (Exception ignored) { paired = false; }
            boolean ok = paired;
            runOnUiThread(() -> {
                if (session != current || isFinishing()) return;
                if (!ok) result("تعذّر الاقتران. تحقّق من المنفذين وجرّب رمزًا جديدًا.", false);
                else review(current);
            });
        }, "sitr-lab-pair").start();
    }

    private void review(PhoneLabSession current) {
        if (!allowed()) { result(UNAVAILABLE, false); return; }
        screen("٢ من ٢  ·  تم الاقتران فقط");
        text("أغلق نافذة الاقتران وارجع إلى سِتر. يمكنك إبقاء الشاشة منقسمة.", GREEN);
        text("تعيين سِتر مالكًا للجهاز يمنحه إدارة المحاكي بالكامل، بما فيها فرض سياسات الأمان ومنع إزالة التطبيق. تبقى الصلاحية بعد إيقاف التصحيح.", 0xff854320);
        text("لن نعيد ضبط الجهاز أو نحذف الحسابات أو نفعّل قيود الحماية تلقائيًا. بعد التعيين، أنشئ رمز الحماية وفعّل الحجب بنفسك من سِتر.", INK);
        text("تنتهي مهلة الموافقة خلال دقيقتين. إذا تراجعت، انسَ المفتاح المؤقت وأوقف التصحيح اللاسلكي.", MUTED);
        consent("أوافق على منح سِتر إدارة هذا المحاكي بالكامل.", "lab-owner-consent",
                "تعيين سِتر مالكًا للجهاز", "lab-enroll", () -> enroll(current));
        page.postDelayed(expire, 120_000);
    }

    private void enroll(PhoneLabSession current) {
        if (session != current) return;
        page.removeCallbacks(expire);
        if (!allowed()) { result(UNAVAILABLE, false); return; }
        screen("جارٍ التحقق من تعيين مالك الجهاز…");
        text("انتظر النتيجة. قد يكتمل التعيين حتى لو غادرت هذه الشاشة.", INK);
        new Thread(() -> {
            boolean enrolled;
            try { enrolled = current.enroll(getApplicationContext()); }
            catch (Exception ignored) { enrolled = false; }
            boolean ok = enrolled;
            runOnUiThread(() -> {
                if (session != current || isFinishing()) return;
                result(ok ? "تم التحقّق من أن سِتر مالك الجهاز."
                        : "تعذّر تأكيد التعيين. راجع حالة مالك الجهاز في سِتر قبل أي محاولة أخرى.", ok);
            });
        }, "sitr-lab-enroll").start();
    }

    private void result(String message, boolean enrolled) {
        release(false);
        screen(message);
        text(CLEANUP, INK);
        if (enrolled) text("عُد إلى سِتر، أنشئ رمز الحماية واحفظه بأمان، ثم فعّل الحجب واختبره.", GREEN);
        back();
    }

    private void release(boolean exitLab) {
        page.removeCallbacks(expire);
        PhoneLabSession old = session;
        session = null;
        if (old == null && !exitLab) return;
        new Thread(() -> {
            try { if (old != null) old.close(); }
            finally { if (exitLab) Process.killProcess(Process.myPid()); }
        }, "sitr-lab-close").start();
    }

    // Switching focus between visible split-screen panes is fine. Leaving the lab is not consent.
    @Override protected void onStop() {
        clearInputs();
        if (approval != null) approval.setChecked(false);
        if (session != null && !isFinishing() && !isChangingConfigurations()) {
            result("انتهت الجلسة عند مغادرة الشاشة. راجع حالة مالك الجهاز في سِتر.", false);
        }
        super.onStop();
    }

    @Override protected void onDestroy() {
        clearInputs();
        boolean exitLab = isFinishing() && (getPackageName() + ":phone_lab").equals(Application.getProcessName());
        super.onDestroy();
        release(exitLab);
    }
}
