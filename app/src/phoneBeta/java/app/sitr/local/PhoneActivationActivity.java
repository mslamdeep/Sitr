package app.sitr.local;

import static app.sitr.local.SitrViews.*;

import android.app.Activity;
import android.app.Application;
import android.graphics.Color;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.os.SystemClock;
import android.provider.Settings;
import android.text.InputFilter;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityManager;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/** Private, one-shot beta flow. The system's pairing prompt stays on the other split-screen pane. */
public final class PhoneActivationActivity extends Activity {
    private static final String CLEANUP = "عند الانتهاء أو الإلغاء، افتح «التصحيح اللاسلكي». اضغط ⁦Sitr-Setup⁩ إن ظهر ضمن الأجهزة المقترنة، واختر «نسيان». ثم أوقف التصحيح اللاسلكي.";
    private static final String UNCERTAIN = "قد يكتمل التعيين بعد إغلاق الشاشة. راجع حالة مالك الجهاز في سِتر قبل أي محاولة أخرى.";
    private static final String EXPIRED = "انتهت مهلة الموافقة. لم يُطلب تعيين مالك للجهاز.";
    private static final int WARNING = 0xff854320;
    private enum Step { CHECK, FORM, PAIRING, REVIEW, ENROLLING, DONE }

    private static volatile Object latest;
    private final Object instance = new Object();
    private final Handler main = new Handler(Looper.getMainLooper());
    private SitrViews ui;
    private ScrollView page;
    private LinearLayout body;
    private EditText connect, pairing, code;
    private CheckBox approval;
    private Step step;
    private long deadline;
    private volatile PhoneActivationSession session;
    private Thread worker, closing;
    private final Runnable timeout = () -> {
        if (step == Step.PAIRING) result("انتهت مهلة الاقتران. لم يُطلب تعيين مالك للجهاز.", false);
        else if (step == Step.REVIEW) result(EXPIRED, false);
        else if (step == Step.ENROLLING) finishEnrollment();
    };

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        latest = instance;
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        if (Build.VERSION.SDK_INT >= 33) {
            setRecentsScreenshotEnabled(false);
            getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                    android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, this::back);
        }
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
        if (getIntent().getExtras() != null || getIntent().getData() != null
                || getIntent().getClipData() != null || !dedicatedProcess()) {
            result("افتح التفعيل من داخل تطبيق سِتر.", false);
        } else if (state != null) {
            result("أُغلقت الجلسة السابقة. تحقّق من حالة الإدارة في سِتر.", false);
        } else if (ready()) {
            checkPhone();
        }
    }

    private boolean dedicatedProcess() {
        return (getPackageName() + ":phone_activation").equals(Application.getProcessName());
    }

    private boolean ready() {
        PhoneActivationSession.Check check = PhoneActivationSession.check(this);
        if (check == PhoneActivationSession.Check.READY) return true;
        result(switch (check) {
            case VERSION -> "تحتاج التجربة إلى أندرويد ١٤ أو ١٥ أو ١٦.";
            case UNSUPPORTED -> "يلزم هاتف يدعم الواي فاي وإدارة الجهاز.";
            case USER -> "تحتاج التجربة إلى المستخدم الأساسي على هاتف اختبار بلا ملفات إضافية.";
            case RESTRICTED -> "تصحيح الأخطاء مقيّد على هذا الهاتف. اترك قيود الجهاز كما هي.";
            case MANAGED -> "الجهاز أو ملف المستخدم له مالك بالفعل. راجع حالة الإدارة في سِتر.";
            default -> "تعذّر التحقق من نسخة سِتر أو حالة الإدارة. توقّفنا احتياطيًا.";
        }, false);
        return false;
    }

    private void checkPhone() {
        screen(Step.CHECK, "١ من ٣  ·  هل هذا هاتف اختبار؟");
        text("تجربة دون حاسوب لهاتف تملكه، خالٍ من الحسابات والبيانات الشخصية. قد يرفض أندرويد التفعيل.", INK);
        text("افتح إعدادات الهاتف وابحث عن «الحسابات». في سامسونج اختر «الحسابات والنسخ الاحتياطي» ثم «إدارة الحسابات».", INK);
        text("إذا كان هاتفك الأساسي أو وجدت حسابًا، اتركه كما هو واختر التوقّف.", WARNING);
        button("هاتفي الأساسي، أو عليه حسابات، أو لست متأكدًا", "lab-has-accounts", false, () -> {
            if (step != Step.CHECK) return;
            screen(Step.DONE, "توقّفنا قبل الاقتران. احتفظ بحساباتك وبياناتك.");
            text("يمكنك إعداد فلتر المواقع يدويًا دون منح الإدارة. ستبقى إعدادات الحجب قابلة للتغيير.", INK);
            button(getString(R.string.family_guide), "lab-dns-guide", true, ui::familyDnsGuide);
            leaveButton();
        });
        button("هذا هاتف اختبار خالٍ من الحسابات والبيانات", "lab-ready", true, () -> {
            if (step == Step.CHECK && hasWindowFocus()) form();
        });
        leaveButton();
    }

    private void form() {
        if (!ready()) return;
        screen(Step.FORM, "٢ من ٣  ·  الاقتران بهذا الهاتف");
        text("اتصل بشبكة واي فاي خاصة تثق بها. من التطبيقات الأخيرة، اضغط أيقونة سِتر واختر «تقسيم الشاشة»، ثم افتح الإعدادات بجانبه.", INK);
        button("إعدادات الواي فاي", "lab-wifi", false,
                () -> ConnectionActivity.openSettings(this, Settings.ACTION_WIFI_SETTINGS));
        text("افتح «خيارات المطوّر» وشغّل «التصحيح اللاسلكي». إذا غابت الخيارات، اضغط «رقم الإصدار» ٧ مرات في «حول الهاتف» أو «معلومات البرنامج».", INK);
        developerOptions();
        text("اضغط اسم «التصحيح اللاسلكي». أدخل الأرقام بعد النقطتين فقط، دون عنوان الشبكة.", MUTED);
        connect = field("منفذ الاتصال من الشاشة الرئيسية", "lab-connect-port", 5);
        text("اختر «إقران الجهاز باستخدام رمز الاقتران». اترك النافذة مفتوحة وأدخل المنفذ الآخر والرمز منها هنا فقط.", INK);
        pairing = field("منفذ الاقتران من النافذة", "lab-pairing-port", 5);
        code = field("رمز الاقتران من ٦ أرقام", "lab-pairing-code", 6);
        text("الاقتران يمنح سِتر صلاحيات التصحيح على الهاتف. لا نحفظ الرمز. تتطلّب إدارة الجهاز موافقة منفصلة.", WARNING);
        TextView error = text("", 0xff8b3926);
        error.setVisibility(View.GONE);
        error.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_ASSERTIVE);
        consent("أملك هاتف الاختبار، وهو خالٍ من الحسابات والبيانات. أثق بالشبكة وأوافق على الاقتران بسِتر.",
                "lab-consent", "اقتران فقط", "lab-pair", () -> pair(error));
        text(CLEANUP, MUTED);
        leaveButton();
    }

    private void pair(TextView error) {
        if (step != Step.FORM || session != null) return;
        int port = Integer.parseInt("0" + digits(connect));
        int pairPort = Integer.parseInt("0" + digits(pairing));
        String pin = digits(code);
        if (port < 1024 || port > 65535 || pairPort < 1024 || pairPort > 65535
                || port == pairPort || pin.length() != 6) {
            error.setText("أدخل منفذَين مختلفَين من ١٠٢٤ إلى ٦٥٥٣٥ ورمزًا من ٦ أرقام.");
            error.setVisibility(View.VISIBLE);
            return;
        }
        if (!ready()) return;
        getSystemService(InputMethodManager.class).hideSoftInputFromWindow(code.getWindowToken(), 0);
        PhoneActivationSession current = new PhoneActivationSession();
        session = current;
        screen(Step.PAIRING, "جارٍ الاقتران فقط…");
        text("اترك النافذة مفتوحة. تنتهي المحاولة خلال ٢٥ ثانية.", INK);
        text(CLEANUP, MUTED);
        leaveButton();
        arm(25_000);
        worker = new Thread(() -> {
            boolean paired = false;
            try {
                if (session == current) paired = current.pair(port, pairPort, pin);
            } catch (Exception ignored) { /* Never show connection details or the code. */ }
            boolean ok = paired;
            main.post(() -> {
                if (!active(current, Step.PAIRING)) return;
                if (ok) review(current);
                else result(reason(current, "تعذّر الاقتران. أُغلقت المحاولة."), false);
            });
        }, "sitr-beta-pair");
        worker.start();
    }

    private void review(PhoneActivationSession current) {
        if (!ready()) return;
        screen(Step.REVIEW, "٣ من ٣  ·  هل تمنح سِتر الإدارة؟");
        text("تم الاقتران فقط. أمامك دقيقتان للموافقة. قد يرفض أندرويد التعيين.", GREEN);
        text("مالك الجهاز يدير الهاتف بالكامل، ويمكنه فرض الحجب ومنع إزالة التطبيق. تبقى الإدارة بعد إعادة التشغيل وإيقاف التصحيح. قد يتطلب إنهاؤها إعادة ضبط المصنع وفقدان البيانات.", WARNING);
        text("لن يمسح سِتر الجهاز أو يفعّل الحجب في هذه الخطوة. إذا تراجعت، ألغِ الجلسة وأوقف التصحيح.", INK);
        consent("أفهم المخاطر وأوافق على تعيين سِتر مالكًا لهاتف الاختبار ومنحه الإدارة الكاملة.",
                "lab-owner-consent", "تعيين سِتر مالكًا للجهاز", "lab-enroll", () -> enroll(current));
        text(CLEANUP, MUTED);
        leaveButton();
        arm(120_000);
    }

    private void enroll(PhoneActivationSession current) {
        if (!active(current, Step.REVIEW)) return;
        if (!ready()) return;
        screen(Step.ENROLLING, "جارٍ التحقق من إدارة الجهاز…");
        text(UNCERTAIN, INK);
        text(CLEANUP, MUTED);
        leaveButton();
        arm(25_000);
        worker = new Thread(() -> {
            try {
                if (session == current) current.enroll(getApplicationContext());
            } catch (Exception ignored) { /* Confirm with Android even on disconnect. */ }
            main.post(() -> {
                if (!active(current, Step.ENROLLING)) return;
                finishEnrollment();
            });
        }, "sitr-beta-owner");
        worker.start();
    }

    private void finishEnrollment() {
        if (Enrollment.verifiedOwner(this)) result("تم التحقّق من أن سِتر مالك الجهاز.", true);
        else result("تعذّر تأكيد التعيين.\n" + UNCERTAIN, false);
    }

    private static String reason(PhoneActivationSession current, String fallback) {
        String explanation = current.failure();
        return explanation == null || explanation.isEmpty() ? fallback : explanation;
    }

    private void arm(long millis) {
        deadline = SystemClock.elapsedRealtime() + millis;
        main.postDelayed(timeout, millis);
    }

    private boolean active(PhoneActivationSession current, Step expected) {
        if (session != current || step != expected || isFinishing() || isDestroyed()) return false;
        if (SystemClock.elapsedRealtime() < deadline) return true;
        timeout.run();
        return false;
    }

    private void result(String message, boolean enrolled) {
        boolean openedSetup = step != null && step != Step.CHECK;
        release();
        setResult(enrolled ? RESULT_OK : RESULT_CANCELED);
        screen(Step.DONE, message);
        if (openedSetup) {
            text(CLEANUP, WARNING);
            developerOptions();
        }
        text(enrolled ? "عُد إلى سِتر. أنشئ رمز الحماية واحفظه على ورقة، ثم فعّل الحجب واختبره."
                : "على هاتفك الأساسي، استخدم «فحص الجهاز» في مساعد سِتر لويندوز لمعرفة الخيارات المتاحة. لا تُعِد ضبط هاتفك.", INK);
        leaveButton();
    }

    private void screen(Step next, String title) {
        main.removeCallbacks(timeout);
        clearInputs();
        connect = pairing = code = null;
        approval = null;
        step = next;
        body.removeAllViews();
        page.scrollTo(0, 0);
        TextView status = ui.text(body, title, 21, INK, true, 6);
        status.setTextDirection(View.TEXT_DIRECTION_RTL);
        status.setAccessibilityHeading(true);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        identify(status, "lab-status");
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
        identify(field, name);
        field.setLayoutDirection(View.LAYOUT_DIRECTION_LTR);
        field.setTextDirection(View.TEXT_DIRECTION_LTR);
        field.setFilterTouchesWhenObscured(true);
        if (length == 5) {
            field.setTransformationMethod(null);
            field.setRawInputType(InputType.TYPE_CLASS_NUMBER);
        }
        field.setFilters(new InputFilter[]{new InputFilter.LengthFilter(length)});
        field.setImeOptions(EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING | EditorInfo.IME_FLAG_NO_EXTRACT_UI
                | (length == 6 ? EditorInfo.IME_ACTION_DONE : EditorInfo.IME_ACTION_NEXT));
        field.setBackground(ui.shape(ui.fill(FAINT), 12));
        return field;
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

    private Button button(String title, String id, boolean primary, Runnable action) {
        Button button = ui.button(body, title, primary ? GREEN : FAINT, primary ? Color.WHITE : GREEN, action);
        button.setTextDirection(View.TEXT_DIRECTION_RTL);
        identify(button, id);
        return button;
    }

    // Keep the lab selectors for automation without replacing spoken Arabic labels in TalkBack.
    private void identify(View view, String id) {
        AccessibilityManager accessibility = getSystemService(AccessibilityManager.class);
        if (accessibility == null || !accessibility.isTouchExplorationEnabled()) {
            view.setContentDescription(id);
        }
    }

    private void consent(String warning, String checkId, String label, String buttonId, Runnable action) {
        CheckBox check = new CheckBox(this);
        approval = check;
        check.setText(warning);
        check.setTextDirection(View.TEXT_DIRECTION_RTL);
        check.setTextColor(ui.tint(INK));
        check.setTextSize(15);
        check.setMinHeight(ui.dp(48));
        identify(check, checkId);
        check.setFilterTouchesWhenObscured(true);
        check.setSaveEnabled(false);
        ui.add(body, check, 12);
        Button next = button(label, buttonId, true, () -> {
            if (approval == check && check.isChecked() && hasWindowFocus() && !isFinishing()) action.run();
        });
        next.setEnabled(false);
        next.setAlpha(0.45f);
        check.setOnCheckedChangeListener((v, checked) -> {
            next.setEnabled(checked);
            next.setAlpha(checked ? 1f : 0.45f);
        });
    }

    private void developerOptions() {
        button("فتح خيارات المطوّر", "lab-developer", false,
                () -> ConnectionActivity.openSettings(this, Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS));
    }

    private void leaveButton() {
        String label = step == Step.DONE || step == Step.CHECK ? "العودة إلى سِتر"
                : step == Step.ENROLLING ? "إغلاق شاشة التحقّق" : "إلغاء الجلسة";
        button(label, "lab-return", false, this::back);
    }

    @SuppressWarnings("deprecation")
    @Override public void onBackPressed() { back(); }

    private void back() {
        if (step == Step.DONE || step == Step.CHECK) finish();
        else result(step == Step.ENROLLING ? UNCERTAIN : "أُلغيت الجلسة. لم يُطلب تعيين مالك للجهاز.", false);
    }

    private void clearInputs() {
        if (approval != null) approval.setChecked(false);
        if (code != null) {
            code.getText().clear();
            connect.getText().clear();
            pairing.getText().clear();
        }
    }

    private void release() {
        main.removeCallbacks(timeout);
        PhoneActivationSession old = session;
        session = null;
        if (worker != null) worker.interrupt();
        worker = null;
        if (old != null) {
            closing = new Thread(old::close, "sitr-beta-close");
            closing.start();
        }
    }

    @Override protected void onStop() {
        clearInputs();
        if (session != null) {
            result(step == Step.ENROLLING ? UNCERTAIN : "أُغلقت الجلسة عند مغادرة الشاشة.", false);
        }
        super.onStop();
    }

    @Override protected void onDestroy() {
        clearInputs();
        release();
        boolean exit = isFinishing() && dedicatedProcess();
        super.onDestroy();
        if (exit) {
            Thread cleanup = closing;
            new Thread(() -> {
                try {
                    if (cleanup != null) cleanup.join(500);
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                } finally {
                    // A rapid re-open may already have started a new session in this process.
                    if (latest == instance) Process.killProcess(Process.myPid());
                }
            }, "sitr-beta-exit").start();
        }
    }
}
