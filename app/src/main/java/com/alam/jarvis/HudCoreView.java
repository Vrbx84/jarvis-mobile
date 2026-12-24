package com.alam.jarvis;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.util.AttributeSet;
import android.view.View;

public final class HudCoreView extends View {
    public enum State { IDLE, LISTENING, THINKING, SPEAKING }

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private State state = State.IDLE;
    private boolean overdrive;
    private long startedAt = System.currentTimeMillis();

    public HudCoreView(Context context, AttributeSet attrs) {
        super(context, attrs);
        setLayerType(View.LAYER_TYPE_SOFTWARE, null);
    }

    public void setState(State next) {
        state = next;
        startedAt = System.currentTimeMillis();
        invalidate();
    }

    public void setOverdrive(boolean enabled) {
        overdrive = enabled;
        invalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float cx = getWidth() / 2f;
        float cy = getHeight() / 2f;
        float base = Math.min(getWidth(), getHeight()) * 0.32f;
        float phase = (System.currentTimeMillis() - startedAt) / 1000f;
        float speed = state == State.LISTENING || state == State.THINKING ? 5f : 2f;
        float pulse = (float) Math.sin(phase * speed) * (state == State.IDLE ? 3f : 9f);
        int color = overdrive ? 0xFFFF3F70 : (state == State.THINKING ? 0xFF66A9FF : 0xFF45EAD8);

        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(2f);
        paint.setColor(color);
        paint.setShadowLayer(22f, 0, 0, color);
        canvas.drawCircle(cx, cy, base + pulse, paint);
        paint.setShadowLayer(0, 0, 0, 0);
        paint.setStrokeWidth(1f);
        canvas.drawCircle(cx, cy, base * 0.78f, paint);
        canvas.drawCircle(cx, cy, base * 0.55f + pulse * 0.3f, paint);
        RectF arc = new RectF(cx - base * 1.18f, cy - base * 1.18f,
                cx + base * 1.18f, cy + base * 1.18f);
        canvas.drawArc(arc, phase * 25f, 92f, false, paint);
        canvas.drawArc(arc, 180f - phase * 18f, 46f, false, paint);

        paint.setStyle(Paint.Style.FILL);
        paint.setTextAlign(Paint.Align.CENTER);
        paint.setTextSize(15f);
        paint.setColor(0xFFD8FFFF);
        String label = state.name();
        canvas.drawText(label, cx, cy + base + 27f, paint);

        if (state != State.IDLE) postInvalidateDelayed(45);
        else postInvalidateDelayed(120);
    }
}
