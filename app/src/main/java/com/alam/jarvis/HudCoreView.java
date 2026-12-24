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
    private final RectF arcBounds = new RectF();
    private State state = State.IDLE;
    private boolean overdrive;
    private boolean paused;
    private long startedAt = System.currentTimeMillis();

    public HudCoreView(Context context, AttributeSet attrs) {
        super(context, attrs);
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

    public void setPaused(boolean value) {
        if (paused == value) return;
        paused = value;
        if (!paused) invalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (paused) return;
        float cx = getWidth() / 2f;
        float cy = getHeight() / 2f;
        float base = Math.min(getWidth(), getHeight()) * 0.32f;
        float phase = (System.currentTimeMillis() - startedAt) / 1000f;
        float speed = state == State.LISTENING || state == State.THINKING ? 5f : 2f;
        float pulse = (float) Math.sin(phase * speed) * (state == State.IDLE ? 3f : 9f);
        int color = overdrive ? 0xFFFF3F70 : (state == State.THINKING ? 0xFF66A9FF : 0xFF45EAD8);

        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(11f);
        paint.setColor((color & 0x00FFFFFF) | 0x30000000);
        canvas.drawCircle(cx, cy, base + pulse, paint);
        paint.setStrokeWidth(5f);
        paint.setColor((color & 0x00FFFFFF) | 0x70000000);
        canvas.drawCircle(cx, cy, base + pulse, paint);
        paint.setStrokeWidth(2f);
        paint.setColor(color);
        canvas.drawCircle(cx, cy, base * 0.78f, paint);
        canvas.drawCircle(cx, cy, base * 0.55f + pulse * 0.3f, paint);
        arcBounds.set(cx - base * 1.18f, cy - base * 1.18f, cx + base * 1.18f, cy + base * 1.18f);
        canvas.drawArc(arcBounds, phase * 25f, 92f, false, paint);
        canvas.drawArc(arcBounds, 180f - phase * 18f, 46f, false, paint);
        paint.setStrokeWidth(1f);
        paint.setColor((color & 0x00FFFFFF) | 0xAA000000);
        for (int tick = 0; tick < 24; tick++) {
            double angle = Math.toRadians(tick * 15f);
            float inner = base * (tick % 3 == 0 ? 1.04f : 1.10f);
            float outer = base * 1.19f;
            float x1 = cx + (float) Math.cos(angle) * inner;
            float y1 = cy + (float) Math.sin(angle) * inner;
            float x2 = cx + (float) Math.cos(angle) * outer;
            float y2 = cy + (float) Math.sin(angle) * outer;
            canvas.drawLine(x1, y1, x2, y2, paint);
        }

        paint.setStyle(Paint.Style.FILL);
        paint.setTextAlign(Paint.Align.CENTER);
        paint.setTextSize(15f);
        paint.setColor(0xFFD8FFFF);
        String label = state.name();
        canvas.drawText(label, cx, cy + base + 27f, paint);

        if (!paused) postInvalidateDelayed(state == State.IDLE ? 100 : 33);
    }
}
