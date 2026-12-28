package app.sitr.local;

import static app.sitr.local.SitrViews.*;

import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

/** A simplified Settings screen. The highlighted row wraps and scales with the user's text size. */
final class GuideTarget extends Drawable {
    private final SitrViews ui;
    private final boolean desktop;
    private final Paint pen = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path pointer = new Path();

    static void add(SitrViews ui, LinearLayout parent, String label, boolean desktop) {
        TextView row = ui.text(parent, label, 15, INK, true, 18);
        row.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        row.setGravity(Gravity.CENTER);
        row.setPadding(ui.dp(24), ui.dp(44), ui.dp(66), ui.dp(41));
        row.setBackground(new GuideTarget(ui, desktop));
    }

    private GuideTarget(SitrViews ui, boolean desktop) {
        this.ui = ui;
        this.desktop = desktop;
        pen.setStrokeCap(Paint.Cap.ROUND);
    }

    @Override public void draw(Canvas canvas) {
        Rect bounds = getBounds();
        float unit = ui.dp(100) / 100f;
        float width = bounds.width() / unit, height = bounds.height() / unit;
        if (width < 90 || height < 90) return;
        int saved = canvas.save();
        canvas.translate(bounds.left, bounds.top);
        canvas.scale(unit, unit);
        float right = width - 42, mid = right / 2, y = (height + 3) / 2;
        int frame = ui.night ? 0xff80b3a6 : 0xff205045;
        float radius = desktop ? 9 : 18;
        pen.setColor(frame);
        canvas.drawRoundRect(0, 0, right, height - 6, radius, radius, pen);
        pen.setColor(ui.fill(SURFACE));
        canvas.drawRoundRect(3, 3, right - 3, height - 9, radius - 2, radius - 2, pen);
        pen.setColor(frame);
        if (desktop) {
            canvas.drawRoundRect(mid - 35, height - 7, mid + 35, height, 3, 3, pen);
            for (int i=0; i<3; i++) canvas.drawCircle(14 + 8*i, 12, 2, pen);
        } else {
            canvas.drawRoundRect(mid - 14, 8, mid + 14, 11, 2, 2, pen);
        }
        pen.setColor(ui.night ? 0xff42645a : 0xffcbded7);
        canvas.drawRoundRect(right * .45f, 22, right - 16, 26, 2, 2, pen);
        canvas.drawRoundRect(right * .61f, height - 24, right - 16, height - 20, 2, 2, pen);
        pen.setColor(ui.night ? 0xff14503e : MINT);
        canvas.drawRoundRect(12, 35, right - 12, height - 32, 9, 9, pen);
        pen.setColor(ui.tint(GREEN));
        pointer.rewind();
        pointer.moveTo(right - 9, y);
        pointer.lineTo(right + 9, y - 11);
        pointer.lineTo(right + 9, y + 11);
        pointer.close();
        canvas.drawPath(pointer, pen);
        pen.setStrokeWidth(5);
        canvas.drawLine(right + 7, y, width - 5, y, pen);
        canvas.restoreToCount(saved);
    }

    @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    @Override public void setAlpha(int alpha) { pen.setAlpha(alpha); }
    @Override public void setColorFilter(ColorFilter filter) { pen.setColorFilter(filter); }
}
