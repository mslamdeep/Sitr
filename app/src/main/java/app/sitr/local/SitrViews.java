package app.sitr.local;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.text.InputFilter;
import android.text.InputType;
import android.text.method.PasswordTransformationMethod;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

final class SitrViews {
    static final int INK = 0xff103830, GREEN = 0xff086b54, MUTED = 0xff49635c;
    static final int MINT = 0xffadf2ce, FAINT = 0xffe5f1e9, SAND = 0xffffdda1;
    static final int SURFACE = Color.WHITE;
    final boolean night;
    private final Context context;

    SitrViews(Context context) {
        this.context = context;
        night = (context.getResources().getConfiguration().uiMode &
                android.content.res.Configuration.UI_MODE_NIGHT_MASK)
                == android.content.res.Configuration.UI_MODE_NIGHT_YES;
    }

    int tint(int color) {
        if (!night) return color;
        if (color == 0xff8b3926) return 0xffffad99;
        if (color == INK) return 0xffeef7f3;
        if (color == MUTED) return 0xffb6cec6;
        if (color == GREEN) return 0xff94eac7;
        if (color == 0xff854320) return 0xffffc68f;
        return color;
    }
    int fill(int color) {
        if (!night) return color;
        if (color == SURFACE) return 0xff142e29;
        return color == FAINT ? 0xff23453b : color;
    }

    int dp(int n) {
        return Math.round(n * context.getResources().getDisplayMetrics().density);
    }

    LinearLayout layout(boolean horizontal) {
        LinearLayout view = new LinearLayout(context);
        view.setLayoutDirection(I18n.layoutDirection());
        view.setOrientation(horizontal ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
        view.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
        return view;
    }

    void brand(LinearLayout parent, int size) {
        LinearLayout group = layout(true);
        ImageView shield = new ImageView(context);
        shield.setImageResource(R.drawable.ic_sitr);
        shield.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        group.addView(shield, dp(size), dp(size));
        ImageView name = new ImageView(context);
        name.setImageResource(R.drawable.sitr_wordmark);
        name.setContentDescription(context.getString(R.string.app_name));
        name.setAdjustViewBounds(true);
        if (night) name.setImageTintList(ColorStateList.valueOf(tint(INK)));
        LinearLayout.LayoutParams letters = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, dp(size-3));
        letters.setMarginStart(dp(4));
        group.addView(name, letters);
        parent.addView(group, new LinearLayout.LayoutParams(0, dp(size), 1f));
    }

    void add(LinearLayout parent, View child, int space) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        params.topMargin = dp(space);
        parent.addView(child,params);
    }

    GradientDrawable shape(int color, int radius) {
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(color);
        bg.setCornerRadius(dp(radius));
        return bg;
    }

    LinearLayout card(LinearLayout parent, int background) {
        LinearLayout card = layout(false);
        GradientDrawable bg = shape(fill(background), 21);
        if (background == SURFACE) bg.setStroke(dp(1),night ? 0xff28473c : 0xffdde8e1);
        card.setBackground(bg);
        card.setPadding(dp(17),dp(15),dp(17),dp(17));
        add(parent,card,15);
        return card;
    }

    TextView text(LinearLayout parent, String label, int sp, int color, boolean bold, int space) {
        TextView view = new TextView(context);
        view.setText(label);
        view.setTextSize(sp);
        view.setTextColor(tint(color));
        view.setGravity(Gravity.START);
        view.setTextDirection(I18n.textDirection());
        view.setTypeface(Typeface.create("sans-serif",bold ? Typeface.BOLD : Typeface.NORMAL));
        view.setLineSpacing(dp(1),1.02f);
        view.setBreakStrategy(android.graphics.text.LineBreaker.BREAK_STRATEGY_SIMPLE);
        view.setHyphenationFrequency(android.text.Layout.HYPHENATION_FREQUENCY_NONE);
        add(parent,view,space);
        return view;
    }

    Button button(LinearLayout parent, String label, int bg, int fg, Runnable action) {
        Button btn = new Button(context);
        btn.setText(label);
        btn.setTextColor(bg == FAINT || bg == Color.TRANSPARENT ? tint(fg) : fg);
        btn.setFilterTouchesWhenObscured(true);
        btn.setTextSize(16);
        btn.setTextDirection(I18n.textDirection());
        btn.setBreakStrategy(android.graphics.text.LineBreaker.BREAK_STRATEGY_SIMPLE);
        btn.setHyphenationFrequency(android.text.Layout.HYPHENATION_FREQUENCY_NONE);
        btn.setAllCaps(false);
        btn.setTypeface(Typeface.DEFAULT_BOLD);
        btn.setMinHeight(dp(50));
        btn.setPadding(dp(10),dp(9),dp(10),dp(9));
        btn.setBackground(new RippleDrawable(ColorStateList.valueOf(0x3324765c),shape(fill(bg),15),null));
        btn.setStateListAnimator(null);
        btn.setOnClickListener(v -> action.run());
        add(parent,btn,13);
        return btn;
    }

    // Both entry points use the exact Android DoT hostname used by DevicePolicyManager.
    void familyDnsGuide() {
        android.widget.ScrollView scroll=new android.widget.ScrollView(context);
        scroll.setLayoutDirection(I18n.layoutDirection());
        LinearLayout body=layout(false);
        body.setPadding(dp(20),dp(18),dp(20),dp(12));
        scroll.addView(body);
        text(body,context.getString(R.string.family_title),20,INK,true,0).setAccessibilityHeading(true);
        text(body,context.getString(R.string.family_features),15,INK,false,8);
        text(body,context.getString(R.string.family_search),15,INK,false,6);
        text(body,context.getString(R.string.family_automatic),15,GREEN,true,10);
        text(body,context.getString(R.string.family_manual),16,INK,true,14).setAccessibilityHeading(true);
        text(body,context.getString(R.string.family_step_1),15,INK,false,6);
        TextView host=text(body,Policy.HOST,15,GREEN,true,8);
        host.setTextDirection(View.TEXT_DIRECTION_LTR);
        host.setLayoutDirection(View.LAYOUT_DIRECTION_LTR);
        host.setGravity(Gravity.CENTER);
        host.setBackground(shape(fill(FAINT),12));
        host.setPadding(dp(9),dp(11),dp(9),dp(11));
        host.setTextIsSelectable(true);
        TextView response=new TextView(context);
        Button copy=button(body,context.getString(R.string.family_copy),GREEN,Color.WHITE,()->{
            try {
                android.content.ClipboardManager clipboard=context.getSystemService(android.content.ClipboardManager.class);
                clipboard.setPrimaryClip(android.content.ClipData.newPlainText(
                        context.getString(R.string.family_title), Policy.HOST));
                response.setText(R.string.family_copied);
            } catch (RuntimeException unavailable) {
                response.setText(R.string.family_copy_error);
            }
            response.setVisibility(View.VISIBLE);
        });
        copy.setCompoundDrawablesRelative(symbol(R.drawable.ic_globe,Color.WHITE,18),null,null,null);
        response.setTextDirection(I18n.textDirection());
        response.setTextColor(tint(GREEN));
        response.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        response.setVisibility(View.GONE);
        add(body,response,4);
        text(body,context.getString(R.string.family_step_2),15,INK,false,10);
        text(body,context.getString(R.string.family_step_3),15,INK,false,8);
        text(body,context.getString(R.string.family_manual_note),14,MUTED,false,10);
        text(body,context.getString(R.string.family_limits),14,MUTED,false,6);
        showDialog(new android.app.AlertDialog.Builder(context).setView(scroll)
                .setPositiveButton(I18n.t("حسنًا"),null).create());
    }

    Drawable symbol(int res, int color, int size) {
        Drawable icon = context.getDrawable(res).mutate();
        icon.setTint(color);
        icon.setBounds(0,0,dp(size),dp(size));
        return icon;
    }

    void showDialog(android.app.AlertDialog dialog) {
        android.view.Window window = dialog.getWindow();
        window.getDecorView().setLayoutDirection(I18n.layoutDirection());
        window.setBackgroundDrawable(shape(fill(SURFACE),23));
        window.getDecorView().setClipToOutline(true);
        dialog.show();
        int width = context.getResources().getDisplayMetrics().widthPixels;
        if (width > dp(80)) {
            window.setLayout(Math.min(width-dp(28),dp(510)),android.view.WindowManager.LayoutParams.WRAP_CONTENT);
        }
        for (int id : new int[]{android.app.AlertDialog.BUTTON_POSITIVE, android.app.AlertDialog.BUTTON_NEGATIVE,
                android.app.AlertDialog.BUTTON_NEUTRAL}) {
            Button b = dialog.getButton(id);
            if (b == null) continue;
            boolean positive = id == android.app.AlertDialog.BUTTON_POSITIVE;
            b.setFilterTouchesWhenObscured(true);
            b.setTextColor(tint(positive ? GREEN : MUTED));
            b.setTextSize(16);
            b.setMinHeight(dp(48));
            if (positive) b.setTypeface(Typeface.DEFAULT_BOLD);
        }
    }

    void divider(LinearLayout panel, int space) {
        View line = new View(context);
        line.setBackgroundColor(night ? 0xff2b4640 : 0xffe4ece6);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, Math.max(1,dp(1)));
        params.topMargin = dp(space);
        panel.addView(line, params);
    }

    // Use identical tap targets for all management actions, including multiline labels.
    void actionRow(Button button, int icon, boolean destructive) {
        int fg = tint(destructive ? 0xff8b3926 : INK);
        int accent = tint(destructive ? 0xff8b3926 : GREEN);
        button.setTextColor(fg);
        button.setTextSize(15);
        button.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
        button.setMinHeight(dp(52));
        button.setPadding(dp(2),dp(9),dp(2),dp(9));
        button.setCompoundDrawablesRelative(symbol(icon,accent,21),null,
                symbol(R.drawable.ic_arrow,tint(MUTED),17),null);
        button.setCompoundDrawablePadding(dp(11));
        button.setBackground(new RippleDrawable(ColorStateList.valueOf(0x2424765c),
                shape(Color.TRANSPARENT,10),null));
        ((LinearLayout.LayoutParams) button.getLayoutParams()).topMargin = 0;
    }

    EditText number(LinearLayout parent, String label) {
        EditText field = new EditText(context);
        field.setHint(label);
        field.setTextSize(17);
        field.setHintTextColor(tint(MUTED));
        field.setTextColor(tint(INK));
        field.setGravity(Gravity.CENTER);
        field.setMinHeight(dp(52));
        field.setSaveEnabled(false);
        field.setLongClickable(false);
        field.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_VARIATION_PASSWORD);
        field.setKeyListener(android.text.method.DigitsKeyListener.getInstance("0123456789٠١٢٣٤٥٦٧٨٩۰۱۲۳۴۵۶۷۸۹"));
        field.setRawInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_VARIATION_PASSWORD);
        field.setTransformationMethod(PasswordTransformationMethod.getInstance());
        field.setFilters(new InputFilter[] {new InputFilter.LengthFilter(16)});
        field.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        add(parent,field,7);
        return field;
    }
}
