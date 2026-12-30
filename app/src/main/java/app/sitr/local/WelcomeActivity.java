package app.sitr.local;

import static app.sitr.local.SitrViews.*;

import android.content.Context;
import android.content.Intent;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.LayerDrawable;
import android.os.Build;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/** Read-only introduction. All permissions and authenticated actions stay in the setup flow. */
public final class WelcomeActivity extends LocalizedActivity {
    static final int CHECK_NETWORK = RESULT_FIRST_USER;
    static final String CONNECT = "connect";
    private boolean quickStart;
    private static final String PREF = "sitr_first_run", FINISHED = "finished", STEP = "step";
    private static final String[] NUMBERS = {"١", "٢", "٣", "٤"};
    private static final int[] TITLES = {
        R.string.guide_welcome, R.string.guide_enrollment, R.string.guide_pin, R.string.guide_confirm
    };
    private static final int[] SYMBOLS = {
        R.drawable.ic_info, R.drawable.ic_device, R.drawable.ic_lock, R.drawable.ic_scan
    };
    private static final int[] SCENES = {
        R.drawable.guide_filter, R.drawable.guide_device, R.drawable.guide_paper, R.drawable.guide_test
    };
    private final View[] segments = new View[TITLES.length];
    private int step;
    private SitrViews ui;
    private Policy policy;
    private TextView position, heading, body, hint;
    private ImageView hintIcon;
    private Button previous, next, windows, familyGuide, phone;
    private ImageView illustration;
    private ScrollView scroll;

    static boolean finished(Context context) {
        return context.getSharedPreferences(PREF, MODE_PRIVATE).getBoolean(FINISHED, false);
    }

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        ui = new SitrViews(this);
        policy = new Policy(this);
        int savedStep = saved != null ? saved.getInt(STEP) :
                getSharedPreferences(PREF, MODE_PRIVATE).getInt(STEP, 0);
        step = Math.max(0, Math.min(savedStep, TITLES.length - 1));
        quickStart = saved != null ? saved.getBoolean(CONNECT) :
                getIntent().getBooleanExtra(CONNECT, false) && !finished(this)
                        && !getSharedPreferences(PREF, MODE_PRIVATE).contains(STEP);
        build();
        if (Build.VERSION.SDK_INT >= 33) {
            getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                    android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, this::back);
        }
    }

    @Override protected void onResume() {
        super.onResume();
        if (!isFinishing()) {
            if (quickStart && EnrollmentIdentity.manager(this) != EnrollmentIdentity.Manager.NO_VISIBLE_OWNER) {
                quickStart = false;
                build();
            }
            if (!quickStart) render();
        }
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request == ActivationGuideActivity.REQUEST && result == RESULT_OK) complete(RESULT_OK);
    }

    @Override protected void onSaveInstanceState(Bundle out) {
        out.putInt(STEP, step);
        out.putBoolean(CONNECT, quickStart);
        super.onSaveInstanceState(out);
    }

    @SuppressWarnings("deprecation")
    @Override public void onBackPressed() { back(); }

    private void back() {
        if (step == 0) finish();
        else changeStep(-1);
    }

    private void changeStep(int delta) {
        step += delta;
        if (!finished(this)) getSharedPreferences(PREF, MODE_PRIVATE).edit().putInt(STEP, step).apply();
        render();
        scroll.scrollTo(0, 0);
        heading.sendAccessibilityEvent(android.view.accessibility.AccessibilityEvent.TYPE_VIEW_FOCUSED);
    }

    private void complete(int result) {
        getSharedPreferences(PREF, MODE_PRIVATE).edit().putBoolean(FINISHED, true).remove(STEP).apply();
        setResult(result);
        finish();
    }

    private void advance() {
        if (step < TITLES.length - 1) changeStep(1);
        else complete(policy.isOwner() && policy.hasFilter() ? CHECK_NETWORK : RESULT_OK);
    }

    private LinearLayout.LayoutParams rowItem(float weight) {
        return new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, weight);
    }

    private void connect(boolean wireless) {
        if (EnrollmentIdentity.manager(this) != EnrollmentIdentity.Manager.NO_VISIBLE_OWNER) {
            complete(RESULT_OK);
            return;
        }
        ActivationGuideActivity.launch(this, wireless);
    }

    // Keep the four-page explanation available, but do not require reading it to reach setup.
    private void connectionChoice(LinearLayout page, ImageView scene) {
        scene.setImageDrawable(new LayerDrawable(new Drawable[]{
                getDrawable(R.drawable.guide_backdrop), getDrawable(R.drawable.guide_device)}));
        ui.text(page, I18n.t("كيف توصل هاتفك بالكمبيوتر؟"), 23, INK, true, 14)
                .setAccessibilityHeading(true);
        ui.text(page, getString(R.string.guide_windows_pc), 16, INK, false, 8);
        ui.button(page, I18n.t("التوصيل بالكابل"), GREEN, Color.WHITE, () -> connect(false));
        if (ConnectionActivity.supportsWireless(this))
            ui.button(page, I18n.t("الاتصال لاسلكيًا"), FAINT, GREEN, () -> connect(true));
        ui.text(page, getString(ActivationGuideActivity.accountHint(this)), 14, MUTED, false, 12);
        ui.button(page, I18n.t("دليل البداية"), Color.TRANSPARENT, GREEN, () -> {
            quickStart = false;
            build();
            render();
        });
        ui.button(page, I18n.t("طرق التفعيل الأخرى"), Color.TRANSPARENT, GREEN,
                () -> complete(RESULT_OK));
    }

    private void build() {
        LinearLayout page = ui.layout(false);
        page.setGravity(Gravity.TOP | Gravity.START);
        Configuration config = getResources().getConfiguration();
        int h = config.screenHeightDp;
        if (quickStart && (EnrollmentIdentity.manager(this) != EnrollmentIdentity.Manager.NO_VISIBLE_OWNER
                || OwnershipWizard.phoneOption(this, "PhoneActivationActivity") != null))
            quickStart = false;
        boolean compact = h < 740 || config.fontScale > 1.2f;
        boolean scrollEntirePage = h < 440 || config.fontScale > 1.6f;
        int side = Math.max(ui.dp(config.screenWidthDp < 360 ? 16 : 20),
                (getResources().getDisplayMetrics().widthPixels - ui.dp(510)) / 2);
        // Older Android versions can consume all system insets before reaching the content.
        page.setPadding(side, ui.dp(6), side, ui.dp(14));
        page.setOnApplyWindowInsetsListener((v, i) -> {
            v.setPadding(side + i.getSystemWindowInsetLeft(), ui.dp(6) + i.getSystemWindowInsetTop(),
                    side + i.getSystemWindowInsetRight(), ui.dp(14) + i.getSystemWindowInsetBottom());
            return i;
        });

        LinearLayout header = ui.layout(true);
        ui.add(page, header, 0);
        ui.brand(header, 37);
        I18n.languageButton(this,ui,header);
        Button skip = ui.button(header, getString(R.string.guide_skip), Color.TRANSPARENT,
                GREEN, () -> complete(RESULT_CANCELED));
        skip.setLayoutParams(new LinearLayout.LayoutParams(-2, -2));
        skip.setTextSize(15);
        skip.setPaddingRelative(ui.dp(8), 0, ui.dp(3), 0);
        skip.setMaxWidth(getResources().getDisplayMetrics().widthPixels / 3);

        LinearLayout progress = ui.layout(true);
        ui.add(page, progress, 10);
        position = ui.text(progress, "", 14, MUTED, true, 0);
        position.setLayoutParams(new LinearLayout.LayoutParams(-2, -2));
        position.setPaddingRelative(0, 0, ui.dp(12), 0);
        for (int i = 0; i < segments.length; i++) {
            segments[i] = new View(this);
            LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(0, ui.dp(5), 1);
            size.setMarginStart(ui.dp(5));
            progress.addView(segments[i], size);
        }

        scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setVerticalFadingEdgeEnabled(true);
        scroll.setFadingEdgeLength(ui.dp(8));
        scroll.setLayoutDirection(I18n.layoutDirection());
        scroll.setVerticalScrollBarEnabled(compact);
        LinearLayout content = ui.layout(false);
        int spacing = ui.dp(compact ? 10 : 18);
        content.setPadding(0, spacing, 0, spacing);
        if (scrollEntirePage) {
            scroll.addView(page);
            ui.add(page, content, 0);
        } else {
            page.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
            scroll.addView(content);
        }
        illustration = new ImageView(this);
        illustration.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        int compactHeight = config.fontScale > 1.2f || h < 550 ? 96 : 128;
        content.addView(illustration, new LinearLayout.LayoutParams(-1,
                ui.dp(compact ? compactHeight : Math.min(242, h / 4))));
        if (quickStart) {
            progress.setVisibility(View.GONE);
            connectionChoice(content, illustration);
            setContentView(scrollEntirePage ? scroll : page);
            return;
        }
        heading = ui.text(content, "", compact ? 23 : 27, INK, true, compact ? 10 : 22);
        heading.setAccessibilityHeading(true);
        body = ui.text(content, "", 17, INK, false, 8);
        body.setLineSpacing(ui.dp(3), 1.03f);
        android.content.pm.ActivityInfo beta = OwnershipWizard.phoneOption(this, "PhoneActivationActivity");
        if (beta != null) {
            phone = ui.button(content, beta.loadLabel(getPackageManager()).toString(), GREEN, Color.WHITE,
                    () -> OwnershipWizard.openPhoneOption(this, beta));
            phone.setFilterTouchesWhenObscured(true);
        }
        familyGuide = ui.button(content, getString(R.string.family_guide), FAINT, GREEN, ui::familyDnsGuide);
        windows = ui.button(content, getString(R.string.guide_windows), FAINT, GREEN,
                () -> OwnershipWizard.windowsGuide(this, this::render));
        windows.setVisibility(View.GONE);
        LinearLayout note = ui.layout(true);
        note.setGravity(Gravity.START | Gravity.TOP);
        note.setBackground(ui.shape(ui.fill(FAINT), 18));
        note.setPadding(ui.dp(14), ui.dp(13), ui.dp(14), ui.dp(13));
        ui.add(content, note, 18);
        hintIcon = new ImageView(this);
        hintIcon.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        hintIcon.setColorFilter(ui.tint(GREEN));
        LinearLayout.LayoutParams iconSize = new LinearLayout.LayoutParams(ui.dp(21), ui.dp(21));
        iconSize.topMargin = ui.dp(3);
        iconSize.setMarginEnd(ui.dp(9));
        note.addView(hintIcon, iconSize);
        hint = ui.text(note, "", 15, INK, false, 0);
        hint.setLineSpacing(ui.dp(2), 1.02f);
        hint.setLayoutParams(rowItem(1));

        LinearLayout actions = ui.layout(true);
        ui.add(page, actions, 8);
        previous = ui.button(actions, getString(R.string.guide_previous), Color.TRANSPARENT, GREEN, this::back);
        LinearLayout.LayoutParams prevSize = rowItem(1);
        prevSize.setMarginEnd(ui.dp(6));
        previous.setLayoutParams(prevSize);
        next = ui.button(actions, "", GREEN, Color.WHITE, this::advance);
        next.setLayoutParams(rowItem(2));
        setContentView(scrollEntirePage ? scroll : page);
    }

    private void render() {
        boolean owner = policy.isOwner();
        boolean managed = policy.isManaged();
        boolean last = step == TITLES.length - 1;
        position.setText(getString(R.string.guide_step, I18n.t(NUMBERS[step])));
        for (int i = 0; i < segments.length; i++) {
            segments[i].setBackground(ui.shape(i <= step ? ui.tint(GREEN) :
                    (ui.night ? 0xff34544b : 0xffcedfd5), 3));
        }
        illustration.setImageDrawable(new LayerDrawable(new Drawable[]{
                getDrawable(R.drawable.guide_backdrop), getDrawable(SCENES[step])}));
        heading.setText(TITLES[step]);
        hintIcon.setImageResource(SYMBOLS[step]);
        windows.setVisibility(View.GONE);
        if (phone != null) phone.setVisibility(step <= 1 && !owner
                && EnrollmentIdentity.manager(this) == EnrollmentIdentity.Manager.NO_VISIBLE_OWNER
                ? View.VISIBLE : View.GONE);
        familyGuide.setVisibility(step==0 ? View.VISIBLE : View.GONE);
        switch (step) {
            case 0:
                body.setText(R.string.guide_scope);
                hint.setText(managed ? R.string.guide_replay : R.string.guide_not_enabled);
                break;
            case 1:
                EnrollmentIdentity.Manager role = EnrollmentIdentity.manager(this);
                if (!owner && role == EnrollmentIdentity.Manager.NO_VISIBLE_OWNER)
                    windows.setVisibility(View.VISIBLE);
                body.setText(owner ? R.string.guide_owner : R.string.guide_unmanaged);
                hint.setText(owner ? R.string.guide_owner_tip :
                        role == EnrollmentIdentity.Manager.ANDOFF_VERIFIED ||
                        role == EnrollmentIdentity.Manager.ANDOFF_UNKNOWN ||
                        role == EnrollmentIdentity.Manager.OTHER ? R.string.guide_transfer : R.string.guide_paths);
                break;
            case 2:
                body.setText(R.string.guide_pin_body);
                hint.setText(R.string.guide_dns);
                break;
            case 3:
                body.setText(R.string.guide_probe);
                hint.setText(R.string.guide_bypass);
                break;
        }
        previous.setVisibility(step == 0 ? View.GONE : View.VISIBLE);
        next.setText(!last ? R.string.guide_next : !owner ? R.string.guide_setup :
                policy.hasFilter() ? R.string.guide_check : R.string.guide_continue);
    }
}
