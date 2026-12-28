package app.sitr.local;

import android.app.Activity;
import android.app.Application;
import android.os.Bundle;
import android.app.AlertDialog;
import android.content.Context;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.graphics.drawable.StateListDrawable;
import android.text.InputFilter;
import android.text.InputType;
import android.text.SpannableStringBuilder;
import android.text.method.PasswordTransformationMethod;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import java.security.GeneralSecurityException;
import java.util.Arrays;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** UI-only entry point. Callers perform the requested action only after onSuccess. */
final class PinDialog {
    enum Mode { CREATE, VERIFY, CHANGE, MAX }

    static final String TIP_TITLE = "نصيحة لحماية نفسك";
    static final String TIP = "ننصحك بكتابة رمز الحماية على ورقة وحفظها في مكان آمن وبعيد عن متناول يدك اليومية، وعدم الاحتفاظ بالرمز على هاتفك، حتى لا تتمكن من تعطيل الحماية بسهولة في لحظات الضعف، مع إمكانية الوصول إليه عند الضرورة.";
    static final String ACK = "لقد حفظت رمز الحماية في مكان آمن";
    private static final ExecutorService WORK = Executors.newSingleThreadExecutor();

    private final Activity host;
    private final Mode mode;
    private final Runnable onSuccess;
    private final PinStore store;
    private final boolean creating, checkingCurrent, dark;
    private final PinStore.Change change;
    private final Runnable expireChange = this::expire;
    private final int ink, muted, accent, warning, surface, tint;
    private final Context context;
    private final AlertDialog dialog;
    private final ScrollView scroll;
    private final LinearLayout body, paperStep, entryStep;
    private final EditText current, repeat;
    private final PaperCodeView paper;
    private final TextView error;
    private final CheckBox confirmation;
    private boolean busy, confirming;
    private static java.lang.ref.WeakReference<AlertDialog> activeDialog=new java.lang.ref.WeakReference<>(null);
    static boolean showing() {
        AlertDialog active=activeDialog.get();
        return active!=null && active.isShowing();
    }

    static void show(Activity host, Mode mode, Runnable onSuccess) {
        String title;
        switch (mode) {
            case CREATE: title = I18n.t("إنشاء رمز الحماية"); break;
            case CHANGE: title = I18n.t("تغيير رمز الحماية"); break;
            case MAX: title = I18n.t("تأكيد حجب المواقع"); break;
            default: title = I18n.t("تأكيد رمز الحماية");
        }
        show(host, mode, title, "", onSuccess);
    }

    static void show(Activity host, Mode mode, String heading, String description, Runnable onSuccess) {
        if (host.isFinishing() || host.isDestroyed() || showing()) return;
        if (mode == Mode.CREATE && new PinStore(host).exists()) {
            Toast.makeText(host, I18n.t("لديك رمز محفوظ. اختر «تغيير رمز الحماية»."), Toast.LENGTH_LONG).show();
            return;
        }
        new PinDialog(host, mode, heading, description, onSuccess, null).open();
    }

    private PinDialog(Activity host, Mode mode, String heading, String description, Runnable onSuccess,
                      PinStore.Change change) {
        this.host = host;
        this.mode = mode;
        this.onSuccess = onSuccess;
        store = new PinStore(host.getApplicationContext());
        this.change = change;
        boolean replacing = change != null;
        creating = !replacing && (mode == Mode.CREATE || (mode == Mode.MAX && !store.exists()));
        checkingCurrent = !replacing && (mode == Mode.CHANGE || (mode == Mode.MAX && store.needsUpgrade()));
        dark = (host.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
        surface = dark ? 0xff182e2a : 0xffffffff;
        tint = dark ? 0xff23453b : 0xffe5f4ec;
        ink = dark ? 0xffeef7f3 : 0xff13352f;
        muted = dark ? 0xffb6cec6 : 0xff465f57;
        accent = dark ? 0xff94eac7 : 0xff086b54;
        warning = dark ? 0xffffc68f : 0xff893718;
        AlertDialog.Builder builder = new AlertDialog.Builder(host, dark
                ? android.R.style.Theme_Material_Dialog_Alert
                : android.R.style.Theme_Material_Light_Dialog_Alert);
        context = builder.getContext();
        scroll = new ScrollView(context);
        scroll.setLayoutDirection(I18n.layoutDirection());
        scroll.setScrollBarStyle(View.SCROLLBARS_INSIDE_OVERLAY);
        scroll.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            scroll.setImportantForContentCapture(View.IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS);
        }
        body = new LinearLayout(context);
        body.setOrientation(LinearLayout.VERTICAL);
        int inset = dp(host.getResources().getConfiguration().screenWidthDp < 360 ? 16 : 22);
        body.setPadding(inset, dp(20), inset, dp(10));
        body.setGravity(Gravity.START);
        scroll.addView(body, new ScrollView.LayoutParams(-1, -2));
        TextView title = text(body, heading, 21, ink, true, 0);
        title.setAccessibilityHeading(true);
        title.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
        Drawable shield = context.getDrawable(R.drawable.ic_sitr);
        if (shield != null) {
            shield.setBounds(0, 0, dp(34), dp(34));
            title.setCompoundDrawablesRelative(shield, null, null, null);
            title.setCompoundDrawablePadding(dp(11));
        }
        if (description != null && !description.isEmpty()) text(body, description, 16, muted, false, 10);
        if (checkingCurrent) {
            text(body, I18n.t("أدخل رمزك الحالي من الورقة أولًا. لن يظهر رمز جديد قبل التحقّق منه."), 16, muted, false, 10);
        }
        boolean generate = creating || replacing;
        if (generate) {
            paperStep = section();
            text(paperStep, I18n.t("اكتب الرمز على ورقة، ولا تكسل ولا تصوّر الشاشة."), 18, ink, true, 14);
            text(paperStep, I18n.t("اكتب الخانات الـ١٢ من اليسار إلى اليمين. سيختفي الرمز عند المتابعة أو مغادرة التطبيق."), 15, muted, false, 6);
            paper = new PaperCodeView(context);
            add(paperStep, paper, 10);
            text(paperStep, replacing
                    ? I18n.t("لديك ٣ دقائق لتأكيد الرمز الجديد. يبقى رمزك الحالي ساريًا حتى الحفظ.")
                    : I18n.t("لن يُحفظ الرمز حتى تدخله من الورقة. لا يوجد رمز استرداد."), 15, muted, false, 8);
        } else {
            paper = null;
            paperStep = null;
        }
        entryStep = section();
        if (generate) {
            entryStep.setVisibility(View.GONE);
            text(entryStep, I18n.t("أدخل الرمز من الورقة"), 18, accent, true, 13);
            text(entryStep, I18n.t("أدخل ١٢ خانة دون مسافات. تتحوّل الحروف الإنجليزية الصغيرة إلى كبيرة تلقائيًا."), 15, muted, false, 5);
        }
        current = generate ? null : field(checkingCurrent ? I18n.t("الرمز الحالي") : I18n.t("رمز الحماية"));
        repeat = generate ? field(replacing ? I18n.t("الرمز الجديد من الورقة") : I18n.t("رمز الحماية من الورقة")) : null;
        if (generate || (mode == Mode.MAX && !checkingCurrent)) {
            LinearLayout parent = generate ? paperStep : entryStep;
            LinearLayout note = new LinearLayout(context);
            note.setOrientation(LinearLayout.VERTICAL);
            note.setPadding(dp(15), dp(12), dp(15), dp(13));
            note.setBackground(rounded(tint, 16));
            add(parent, note, 14);
            TextView advice = text(note, I18n.t(TIP_TITLE), 17, accent, true, 0);
            advice.setAccessibilityHeading(true);
            text(note, I18n.t(TIP), 15, ink, false, 6);
            confirmation = new CheckBox(context);
            confirmation.setText(I18n.t(ACK));
            confirmation.setTextSize(16);
            confirmation.setTextColor(ink);
            confirmation.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
            confirmation.setPaddingRelative(dp(6), dp(7), 0, dp(7));
            confirmation.setLineSpacing(dp(2), 1.04f);
            confirmation.setButtonTintList(ColorStateList.valueOf(accent));
            confirmation.setMinHeight(dp(48));
            confirmation.setSaveEnabled(false);
            confirmation.setFilterTouchesWhenObscured(true);
            confirmation.setTextDirection(I18n.textDirection());
            add(parent, confirmation, 8);
            if (!generate) {
                current.setOnEditorActionListener((view, action, event) -> {
                    if (action != EditorInfo.IME_ACTION_DONE) return false;
                    hideKeyboard();
                    scroll.post(() -> scroll.smoothScrollTo(0, Math.max(0, note.getTop() - dp(10))));
                    return true;
                });
            }
        } else confirmation = null;
        error = text(body, "", 15, warning, true, 8);
        error.setVisibility(View.GONE);
        error.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_ASSERTIVE);
        String submit = checkingCurrent ? I18n.t("تحقّق من الرمز") : generate ? I18n.t("إخفاء الرمز والمتابعة")
                : mode == Mode.MAX ? I18n.t("تأكيد ومتابعة") : I18n.t("تأكيد");
        dialog = builder.setView(scroll).setNegativeButton(I18n.t("إلغاء"), null)
                .setPositiveButton(submit, null).create();
    }

    private LinearLayout section() {
        LinearLayout group = new LinearLayout(context);
        group.setOrientation(LinearLayout.VERTICAL);
        group.setGravity(Gravity.START);
        add(body, group, 0);
        return group;
    }

    // Register for this host only. Never redisplay a code when returning from another app.
    private final Application.ActivityLifecycleCallbacks privacy = new Application.ActivityLifecycleCallbacks() {
        @Override public void onActivityPaused(Activity activity) {
            if (activity == host) {
                clearSensitive();
                dialog.dismiss();
            }
        }
        @Override public void onActivityCreated(Activity a, Bundle b) {}
        @Override public void onActivityStarted(Activity a) {}
        @Override public void onActivityResumed(Activity a) {}
        @Override public void onActivityStopped(Activity a) {}
        @Override public void onActivitySaveInstanceState(Activity a, Bundle b) {}
        @Override public void onActivityDestroyed(Activity a) {}
    };

    private void clearSensitive() {
        scroll.removeCallbacks(expireChange);
        if (change != null) change.cancel();
        if (paper != null) paper.clear();
        clearFields();
    }

    private void expire() {
        if (!dialog.isShowing() || busy) return;
        clearSensitive();
        dialog.dismiss();
        Toast.makeText(host, I18n.t(PinStore.CHANGE_EXPIRED), Toast.LENGTH_LONG).show();
    }

    private void open() {
        Window window = dialog.getWindow();
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
                | WindowManager.LayoutParams.SOFT_INPUT_STATE_HIDDEN);
        window.setBackgroundDrawable(rounded(surface, 23));
        window.getDecorView().setLayoutDirection(I18n.layoutDirection());
        window.getDecorView().setClipToOutline(true);
        View activityView = host.getWindow().getDecorView();
        View.OnAttachStateChangeListener cleanup = new View.OnAttachStateChangeListener() {
            @Override public void onViewDetachedFromWindow(View v) { dialog.dismiss(); }
            @Override public void onViewAttachedToWindow(View v) {}
        };
        activityView.addOnAttachStateChangeListener(cleanup);
        host.registerActivityLifecycleCallbacks(privacy);
        dialog.setOnDismissListener(d -> {
            host.unregisterActivityLifecycleCallbacks(privacy);
            activityView.removeOnAttachStateChangeListener(cleanup);
            clearSensitive();
        });
        dialog.setOnShowListener(d -> {
            Button submit = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
            styleButton(submit, true);
            submit.setFilterTouchesWhenObscured(true);
            submit.setOnClickListener(v -> submit());
            styleButton(dialog.getButton(AlertDialog.BUTTON_NEGATIVE), false);
        });
        dialog.show();
        activeDialog=new java.lang.ref.WeakReference<>(dialog);
        if (change != null) scroll.postDelayed(expireChange, PinStore.CHANGE_WINDOW_MS);
        int available = host.getResources().getConfiguration().screenWidthDp;
        if (available > 0) {
            int width = Math.min(448, available - (available < 360 ? 24 : 36));
            if (width > 0) window.setLayout(dp(width), WindowManager.LayoutParams.WRAP_CONTENT);
        }
    }

    private void styleButton(Button button, boolean primary) {
        button.setTextColor(primary ? surface : muted);
        button.setAllCaps(false);
        button.setMinHeight(dp(48));
        button.setTextSize(16);
        button.setTypeface(Typeface.DEFAULT_BOLD);
        button.setPaddingRelative(dp(16), dp(8), dp(16), dp(8));
        button.setStateListAnimator(null);
        ColorStateList effect = ColorStateList.valueOf(primary && !dark ? 0x34ffffff : 0x26086b54);
        button.setBackground(new RippleDrawable(effect, rounded(primary ? accent : surface, 14), null));
    }

    private GradientDrawable rounded(int color, int radius) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(color);
        shape.setCornerRadius(dp(radius));
        return shape;
    }

    private void hideKeyboard() {
        InputMethodManager keyboard = context.getSystemService(InputMethodManager.class);
        if (keyboard != null && body.getWindowToken() != null) {
            keyboard.hideSoftInputFromWindow(body.getWindowToken(), 0);
        }
    }

    private void submit() {
        if (busy || !dialog.isShowing()) return;
        error.setVisibility(View.GONE);
        if (paper != null && !confirming) {
            if (!confirmation.isChecked()) {
                showError(I18n.t("اكتب الرمز على ورقة أولًا، ثم أكّد حفظه في مكان آمن."));
                return;
            }
            paper.conceal();
            paperStep.setVisibility(View.GONE);
            confirming = true;
            entryStep.setVisibility(View.VISIBLE);
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setText(
                    mode == Mode.MAX ? I18n.t("تأكيد ومتابعة") : I18n.t("حفظ الرمز"));
            scroll.scrollTo(0, 0);
            repeat.requestFocus();
            return;
        }
        char[] old = current != null ? PinStore.normalize(current.getText()) : null;
        char[] replacement = repeat != null ? PinStore.normalize(repeat.getText()) : null;
        boolean sent = false;
        try {
            if (current != null && old.length == 0) {
                reject(current, I18n.t("أدخل رمزك الحالي دون مسافات. الرموز الرقمية السابقة ما زالت تعمل."));
                return;
            }
            if (paper != null && !paper.matches(replacement)) {
                repeat.getText().clear();
                reject(repeat, I18n.t("الرمز لا يطابق ما عرضه سِتر. راجع الورقة وأعد المحاولة."));
                return;
            }
            if (confirmation != null && !confirmation.isChecked()) {
                hideKeyboard();
                showError(I18n.t("أكّد أنك حفظت الرمز في مكان آمن."));
                return;
            }
            hideKeyboard();
            setBusy(true);
            clearFields();
            WORK.execute(() -> authorize(old, replacement));
            sent = true;
        } finally {
            if (!sent) {
                wipe(old);
                wipe(replacement);
            }
        }
    }

    private void authorize(char[] old, char[] replacement) {
        String issue = null;
        PinStore.Change approved = null;
        try {
            if (creating) store.create(replacement);
            else if (checkingCurrent) approved = store.beginChange(old);
            else if (change != null) change.save(replacement);
            else store.verify(old);
            if (!checkingCurrent && mode == Mode.MAX && store.needsUpgrade()) {
                issue = I18n.t("حدّث رمز الحماية أولًا.");
            }
        } catch (IllegalStateException invalid) {
            issue = invalid.getMessage();
            if (issue == null) issue = I18n.t("تعذّر التحقق من الرمز.");
        } catch (GeneralSecurityException | RuntimeException failure) {
            issue = I18n.t("تعذّر التحقق من الرمز على هذا الجهاز.");
        } finally {
            wipe(old);
            wipe(replacement);
        }
        String result = issue;
        PinStore.Change next = approved;
        host.runOnUiThread(() -> {
            if (!dialog.isShowing() || host.isFinishing() || host.isDestroyed() || host.isChangingConfigurations()) {
                if (next != null) next.cancel();
                return;
            }
            if (result != null) {
                if (change != null) {
                    dialog.dismiss();
                    Toast.makeText(host, result, Toast.LENGTH_LONG).show();
                    return;
                }
                setBusy(false);
                if (confirmation != null && paper == null) confirmation.setChecked(false);
                showError(result);
                return;
            }
            dialog.dismiss();
            if (next != null) {
                new PinDialog(host, mode, I18n.t("رمز الحماية الجديد"), "", onSuccess, next).open();
                return;
            }
            onSuccess.run();
        });
    }

    private void setBusy(boolean value) {
        busy = value;
        dialog.setCancelable(!value);
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(!value);
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setEnabled(!value);
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setAlpha(value ? 0.62f : 1f);
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setAlpha(value ? 0.62f : 1f);
        if (current != null) current.setEnabled(!value);
        if (repeat != null) repeat.setEnabled(!value);
        if (confirmation != null) confirmation.setEnabled(!value);
    }

    private void clearFields() {
        if (current != null) current.getText().clear();
        if (repeat != null) repeat.getText().clear();
    }

    private static void wipe(char[] value) {
        if (value != null) Arrays.fill(value, '\0');
    }

    private void reject(EditText field, String reason) {
        field.setError(reason);
        field.requestFocus();
    }

    private void showError(String reason) {
        error.setText(reason);
        error.setVisibility(View.VISIBLE);
        error.post(() -> error.requestRectangleOnScreen(
                new android.graphics.Rect(0, 0, error.getWidth(), error.getHeight())));
    }

    private EditText field(String label) {
        TextView caption = text(entryStep, label, 15, ink, true, 13);
        EditText input = new EditText(context);
        input.setId(View.generateViewId());
        caption.setLabelFor(input.getId());
        input.setMinHeight(dp(50));
        input.setGravity(Gravity.CENTER);
        input.setTextDirection(View.TEXT_DIRECTION_LTR);
        input.setTextColor(ink);
        input.setTextSize(20);
        input.setLetterSpacing(0.055f);
        input.setSaveEnabled(false);
        input.setLongClickable(false);
        input.setFilterTouchesWhenObscured(true);
        input.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        if (android.os.Build.VERSION.SDK_INT >= 30) input.setImportantForContentCapture(View.IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS);
        input.setSingleLine(true);
        input.setRawInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD
                | InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        input.setImeHintLocales(new android.os.LocaleList(java.util.Locale.ENGLISH));
        input.setTransformationMethod(PasswordTransformationMethod.getInstance());
        input.setImeOptions(EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING | EditorInfo.IME_FLAG_NO_EXTRACT_UI
                | EditorInfo.IME_ACTION_DONE);
        // Normalize pasted and typed text identically, without language-specific case mapping.
        InputFilter canonical = (source, start, end, dest, dstart, dend) -> {
            SpannableStringBuilder converted = null;
            for (int i = start; i < end; i++) {
                char c = PinStore.canonical(source.charAt(i));
                if (c == source.charAt(i)) continue;
                if (converted == null) converted = new SpannableStringBuilder(source, start, end);
                converted.replace(i - start, i - start + 1, String.valueOf(c));
            }
            return converted;
        };
        // Keep an extra character detectable so overlong entries cannot be silently accepted.
        input.setFilters(new InputFilter[]{new InputFilter.LengthFilter(17), canonical});
        StateListDrawable frames = new StateListDrawable();
        GradientDrawable active = rounded(surface, 12);
        active.setStroke(dp(2), accent);
        GradientDrawable resting = rounded(dark ? 0xff112723 : 0xfff7fbf8, 12);
        resting.setStroke(dp(1), dark ? 0xff699588 : 0xff809e93);
        frames.addState(new int[]{android.R.attr.state_focused}, active);
        frames.addState(new int[0], resting);
        input.setBackgroundTintList(null);
        input.setBackground(frames);
        input.setPaddingRelative(dp(10), dp(6), dp(10), dp(6));
        add(entryStep, input, 4);
        return input;
    }

    private TextView text(LinearLayout parent, String label, int sp, int color, boolean bold, int gap) {
        TextView view = new TextView(context);
        view.setText(label);
        view.setTextSize(sp);
        view.setTextColor(color);
        view.setTextDirection(I18n.textDirection());
        view.setGravity(Gravity.START);
        view.setLineSpacing(dp(2), 1.08f);
        if (bold) view.setTypeface(Typeface.DEFAULT_BOLD);
        add(parent, view, gap);
        return view;
    }

    private void add(LinearLayout parent, View view, int gap) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        params.topMargin = dp(gap);
        parent.addView(view, params);
    }

    private int dp(int pixels) {
        return Math.round(context.getResources().getDisplayMetrics().density * pixels);
    }
}
