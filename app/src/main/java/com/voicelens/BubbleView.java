package com.voicelens;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.os.SystemClock;
import android.view.View;
import android.view.animation.LinearInterpolator;

class BubbleView extends View {
    enum Phase { IDLE, PREPARING, PLAYING, WAIT_NEXT, LISTENING, PAUSED }
    private static final long RIPPLE_DURATION_MS = 1000;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final ValueAnimator ripple = ValueAnimator.ofFloat(0f, 1f);
    private int bubbleColor;
    private int waveColor;
    private float opacity;
    private float progress = 1f;
    private long headphonesAlertUntil;
    private Phase phase = Phase.IDLE;
    private boolean dragging;

    BubbleView(Context context) {
        super(context);
        ripple.setDuration(RIPPLE_DURATION_MS);
        ripple.setInterpolator(new LinearInterpolator());
        ripple.addUpdateListener(animation -> {
            progress = (float) animation.getAnimatedValue();
            invalidate();
        });
    }

    void setAppearance(int color, float opacity) {
        bubbleColor = color;
        this.opacity = opacity;
        invalidate();
    }

    void setPhase(Phase phase) {
        this.phase = phase;
        invalidate();
    }

    void setDragging(boolean dragging) {
        this.dragging = dragging;
        invalidate();
    }

    void showRipple(int color) {
        ripple.cancel();
        waveColor = color;
        ripple.start();
    }

    void showHeadphonesOffline(int color) {
        headphonesAlertUntil = SystemClock.uptimeMillis() + RIPPLE_DURATION_MS;
        showRipple(color);
        invalidate();
        postInvalidateDelayed(RIPPLE_DURATION_MS);
    }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float x = getWidth() / 2f;
        float y = getHeight() / 2f;
        float radius = Math.min(x, y) - 1;
        boolean neutral = waveColor == Color.TRANSPARENT;
        float pulse = neutral ? (float) Math.sin(Math.PI * progress) : 0f;
        float opacityShift = opacity > 0.65f ? -0.35f : 0.35f;
        float baseOpacity = opacity + opacityShift * pulse;

        paint.setStyle(Paint.Style.FILL);
        paint.setColor(bubbleColor);
        paint.setAlpha(Math.round(baseOpacity * 255));
        canvas.drawCircle(x, y, radius, paint);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(1f);
        paint.setColor(Color.WHITE);
        paint.setAlpha(Math.round(baseOpacity * 120));
        canvas.drawCircle(x, y, radius, paint);

        if (dragging) {
            paint.setStrokeWidth(Math.max(1f, radius * 0.09f));
            paint.setColor(0xFFCBF8E7);
            canvas.drawCircle(x, y, radius * 0.89f, paint);
        }
        if (phase != Phase.IDLE) {
            drawActivity(canvas, x, y, radius);
            if (phase != Phase.PAUSED && ValueAnimator.areAnimatorsEnabled()) postInvalidateOnAnimation();
        }

        if (progress < 1f) {
            paint.setStrokeWidth(Math.max(1f, radius * 0.095f));
            paint.setColor(neutral ? Color.WHITE : waveColor);
            for (int ring = 0; ring < 3; ring++) {
                float travel = (progress - ring * 0.16f) / 0.68f;
                if (travel <= 0f || travel >= 1f) continue;
                float fade = (float) Math.sin(Math.PI * travel);
                paint.setAlpha(Math.round((neutral ? 140 : 255) * fade));
                canvas.drawCircle(x, y, radius * (0.04f + 0.92f * travel), paint);
            }
        }
        if (SystemClock.uptimeMillis() < headphonesAlertUntil) drawHeadphonesOffline(canvas, x, y, radius);
    }

    private void drawHeadphonesOffline(Canvas canvas, float x, float y, float radius) {
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(0xFF281719);
        canvas.drawCircle(x, y, radius * 0.66f, paint);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeWidth(radius * 0.10f);
        paint.setColor(0xFFFFBCBD);
        float arc = radius * 0.34f;
        canvas.drawArc(x - arc, y - arc, x + arc, y + arc, 180f, 180f, false, paint);
        canvas.drawLine(x - arc, y, x - arc, y + radius * 0.24f, paint);
        canvas.drawLine(x + arc, y, x + arc, y + radius * 0.24f, paint);
        float slash = radius * 0.40f;
        paint.setStrokeWidth(radius * 0.19f);
        paint.setColor(0xFF281719);
        canvas.drawLine(x - slash, y - slash, x + slash, y + slash, paint);
        paint.setStrokeWidth(radius * 0.09f);
        paint.setColor(0xFFFFBCBD);
        canvas.drawLine(x - slash, y - slash, x + slash, y + slash, paint);
        paint.setStrokeCap(Paint.Cap.BUTT);
    }

    private void drawActivity(Canvas canvas, float x, float y, float radius) {
        long time = ValueAnimator.areAnimatorsEnabled() ? SystemClock.uptimeMillis() : 0;
        paint.setColor(0xEECBF8E7);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStyle(Paint.Style.STROKE);
        if (phase == Phase.PREPARING) {
            paint.setStrokeWidth(radius * 0.09f);
            float arc = radius * 0.68f;
            canvas.drawArc(x - arc, y - arc, x + arc, y + arc,
                    time % 1000 * 0.36f - 90f, 112f, false, paint);
        } else if (phase == Phase.WAIT_NEXT) {
            double beat = 2 * Math.PI * (time % 1800) / 1800;
            float pulse = (float) (1 - Math.cos(beat)) / 2;
            paint.setStrokeWidth(radius * 0.075f);
            paint.setAlpha(Math.round(200 - 120 * pulse));
            canvas.drawCircle(x, y, radius * (0.28f + 0.36f * pulse), paint);
            paint.setStyle(Paint.Style.FILL);
            paint.setAlpha(225);
            canvas.drawCircle(x, y, radius * 0.14f, paint);
        } else if (phase == Phase.LISTENING) {
            float orbit = radius * 0.54f;
            float rotation = time % 2000 * 0.18f;
            paint.setStrokeWidth(radius * 0.09f);
            canvas.drawArc(x - orbit, y - orbit, x + orbit, y + orbit,
                    rotation, 95f, false, paint);
            canvas.drawArc(x - orbit, y - orbit, x + orbit, y + orbit,
                    rotation + 180f, 95f, false, paint);
        } else if (phase == Phase.PAUSED) {
            paint.setStrokeWidth(radius * 0.10f);
            float offset = radius * 0.16f;
            float height = radius * 0.27f;
            canvas.drawLine(x - offset, y - height, x - offset, y + height, paint);
            canvas.drawLine(x + offset, y - height, x + offset, y + height, paint);
        } else {
            paint.setStrokeWidth(radius * 0.10f);
            for (int bar = -1; bar <= 1; bar++) {
                double animation = time % 850 * (2 * Math.PI / 850) + bar * 1.55;
                float halfHeight = radius * (0.25f + 0.15f * (float) Math.sin(animation));
                float barX = x + bar * radius * 0.29f;
                canvas.drawLine(barX, y - halfHeight, barX, y + halfHeight, paint);
            }
        }
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeCap(Paint.Cap.BUTT);
    }

    @Override protected void onDetachedFromWindow() {
        ripple.cancel();
        super.onDetachedFromWindow();
    }
}
