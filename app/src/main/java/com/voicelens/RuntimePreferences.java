package com.voicelens;

import android.content.Context;
import android.content.SharedPreferences;

final class RuntimePreferences {
    static final String HIDE_RECENTS = "hide_recents";
    static final String KEEP_ALIVE = "keep_alive";
    static final String MANAGED_EXEMPTION = "managed_exemption";
    static final String HEADPHONES_ONLY = "headphones_only";

    private RuntimePreferences() {}

    static SharedPreferences get(Context context) {
        return context.getSharedPreferences("runtime_options", Context.MODE_PRIVATE);
    }
}
