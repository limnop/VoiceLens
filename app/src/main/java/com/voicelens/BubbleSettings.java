package com.voicelens;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;

final class BubbleSettings {
    static final String SIZE = "size";
    static final String OPACITY = "opacity";
    static final String X = "x";
    static final String Y = "y";
    static final String PRECISE_X = "precise_x";
    static final String PRECISE_Y = "precise_y";
    static final String AGE = "age";
    static final String COLOR = "color";
    static final int DEFAULT_SIZE = 44;
    static final int DEFAULT_OPACITY = 40;
    static final int DEFAULT_X = 100;
    static final int DEFAULT_Y = 55;
    static final int DEFAULT_AGE = 10;
    static final int DEFAULT_COLOR = 0xFF547A72;

    static SharedPreferences preferences(Context context) {
        return context.getSharedPreferences("bubble_settings", Context.MODE_PRIVATE);
    }

    static float position(SharedPreferences preferences, String key, String preciseKey, int fallback) {
        return preferences.getFloat(preciseKey, preferences.getInt(key, fallback) / 100f);
    }

    static void saveDraggedPosition(SharedPreferences.Editor editor, String key, String preciseKey,
                                    int offset, int range) {
        float position = (float) offset / range;
        editor.putFloat(preciseKey, position).putInt(key, Math.round(position * 100));
    }

    static GradientDrawable circle(int color) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setShape(GradientDrawable.OVAL);
        drawable.setColor(color);
        drawable.setStroke(1, Color.argb(120, 255, 255, 255));
        return drawable;
    }

    static int dp(Context context, int value) {
        return Math.round(value * context.getResources().getDisplayMetrics().density);
    }
}
