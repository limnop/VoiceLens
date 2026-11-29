package com.voicelens;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.view.View;
import android.view.animation.LinearInterpolator;

class BubbleView extends View {
    private static final long RIPPLE_DURATION_MS = 1000;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final ValueAnimator ripple = ValueAnimator.ofFloat(0f, 1f);
    private int bubbleColor;
    private int waveColor;
    private float opacity;
    private float progress = 1f;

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

    void showRipple(int color) {
        ripple.cancel();
        waveColor = color;
        ripple.start();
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

        if (progress >= 1f) return;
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

    @Override protected void onDetachedFromWindow() {
        ripple.cancel();
        super.onDetachedFromWindow();
    }
}
