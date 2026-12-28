package app.sitr.local;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.util.TypedValue;
import android.view.View;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;

/** A one-time display. There is no selectable text, saved view state or clipboard action. */
final class PaperCodeView extends View {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final char[] code = PinStore.generate();
    private final float preferredSize;
    private final float charWidth;
    private byte[] challenge;
    private boolean showing = true;

    PaperCodeView(Context context) {
        super(context);
        SitrViews ui = new SitrViews(context);
        setBackground(ui.shape(ui.night ? 0xffadf2ce : 0xff103830, 16));
        setPadding(ui.dp(6), ui.dp(7), ui.dp(6), ui.dp(7));
        setSaveEnabled(false);
        setSaveFromParentEnabled(false);
        setFocusable(false);
        setLongClickable(false);
        setImportantForAutofill(IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            setImportantForContentCapture(IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS);
        }
        setContentDescription(I18n.t("رمز عشوائي من ثلاث مجموعات. اكتب الحروف والأرقام من اليسار إلى اليمين."));
        setLayoutDirection(LAYOUT_DIRECTION_LTR);
        paint.setColor(ui.night ? 0xff103830 : 0xffb3f7d7);
        paint.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
        paint.setTextAlign(Paint.Align.CENTER);
        preferredSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 28,
                getResources().getDisplayMetrics());
        paint.setTextSize(preferredSize);
        charWidth = paint.measureText("M");
    }

    @Override protected void onMeasure(int widthSpec, int heightSpec) {
        int height = Math.round(preferredSize * 1.9f) + getPaddingTop() + getPaddingBottom();
        setMeasuredDimension(resolveSize(Math.round(charWidth * 16), widthSpec),
                resolveSize(height, heightSpec));
    }

    @Override protected void onDraw(Canvas canvas) {
        if (!showing) return;
        int available = getWidth() - getPaddingLeft() - getPaddingRight();
        if (available <= 0) return;
        float cell = available / 3f;
        paint.setTextSize(preferredSize * Math.min(1f, cell / (5 * charWidth)));
        float baseline = (getHeight() - paint.ascent() - paint.descent()) / 2f;
        for (int i = 0; i < 3; i++) {
            canvas.drawText(code, i * 4, 4, getPaddingLeft() + cell * (i + 0.5f), baseline, paint);
        }
    }

    // Only a transient equality check for the second page. PinStore handles the salted verifier.
    private static byte[] fingerprint(char[] candidate) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            for (char c : candidate) digest.update((byte) c);
            return digest.digest();
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    void conceal() {
        if (!showing) return;
        challenge = fingerprint(code);
        hideCode();
    }

    boolean matches(char[] candidate) {
        if (challenge == null || candidate == null || candidate.length != code.length) return false;
        byte[] input = fingerprint(candidate);
        try {
            return MessageDigest.isEqual(input, challenge);
        } finally {
            Arrays.fill(input, (byte) 0);
        }
    }

    private void hideCode() {
        showing = false;
        Arrays.fill(code, '\0');
        invalidate();
        setVisibility(GONE);
    }

    void clear() {
        hideCode();
        if (challenge != null) Arrays.fill(challenge, (byte) 0);
        challenge = null;
    }

    @Override protected void onDetachedFromWindow() {
        clear();
        super.onDetachedFromWindow();
    }
}
