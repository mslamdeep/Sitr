package app.sitr.local;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;
import android.view.View;

/** Decorative status indicator. The adjacent heading always states the outcome in words. */
final class ShieldMark extends View {
    enum State { SETUP, CHECKING, VERIFIED, REVIEW }
    private State state = State.SETUP;
    private final Paint brush = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF lock = new RectF(38,39,58,57);
    private final Path emblem = new Path();
    private final Drawable verified;

    ShieldMark(Context context) {
        super(context);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        brush.setStrokeJoin(Paint.Join.ROUND);
        brush.setStrokeCap(Paint.Cap.ROUND);
        emblem.moveTo(48,16);
        emblem.quadTo(60,23,74,26);
        emblem.lineTo(74,45);
        emblem.quadTo(74,66,48,80);
        emblem.quadTo(22,66,22,45);
        emblem.lineTo(22,26);
        emblem.quadTo(36,23,48,16);
        emblem.close();
        verified = context.getDrawable(R.drawable.sitr_mark);
        verified.setBounds(14,14,82,82);
    }

    void show(State next) {
        if (state != next) {
            state = next;
            invalidate();
        }
    }

    @Override protected void onDraw(Canvas c) {
        super.onDraw(c);
        float scale = Math.min(getWidth(),getHeight())/96f;
        c.save();
        c.translate((getWidth()-96*scale)/2,(getHeight()-96*scale)/2);
        c.scale(scale,scale);
        int accent = state == State.REVIEW ? 0xffffd59b : 0xffa4f5cf;
        brush.setStyle(Paint.Style.STROKE);
        brush.setColor(accent);
        brush.setAlpha(62);
        brush.setStrokeWidth(1.2f);
        c.drawCircle(48,48,44,brush);
        brush.setStyle(Paint.Style.FILL);
        brush.setAlpha(25);
        c.drawCircle(48,48,38,brush);
        brush.setAlpha(230);
        c.drawCircle(17,17,2.3f,brush);
        c.drawCircle(86,70,1.8f,brush);
        // A checkmark would be misleading for pending, review and setup states.
        if (state == State.VERIFIED) {
            brush.setColor(0xffedfff7);
            c.drawCircle(48,48,38,brush);
            verified.draw(c);
            c.restore();
            return;
        }
        brush.setColor(accent);
        c.drawPath(emblem,brush);
        c.save();
        c.clipRect(48,0,96,96);
        brush.setColor(state==State.REVIEW?0xffffb970:0xff5ddbb0);
        c.drawPath(emblem,brush);
        c.restore();
        brush.setColor(0xff0c4036);
        brush.setStyle(Paint.Style.STROKE);
        brush.setStrokeWidth(5);
        switch (state) {
            case REVIEW:
                c.drawLine(48,33,48,49,brush);
                c.drawPoint(48,59,brush); break;
            case CHECKING:
                c.drawPoint(38,46,brush);
                c.drawPoint(48,46,brush);
                c.drawPoint(58,46,brush); break;
            case SETUP:
                brush.setStrokeWidth(3.6f);
                c.drawRoundRect(lock,3,3,brush);
                c.drawArc(42,27,55,41,180,180,false,brush);
                c.drawLine(42,34,42,39,brush);
                c.drawLine(48,46,48,50,brush); break;
        }
        c.restore();
    }
}
