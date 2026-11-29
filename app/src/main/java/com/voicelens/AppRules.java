package com.voicelens;

import android.content.Context;
import android.content.SharedPreferences;

final class AppRules {
    enum Mode {
        DEFAULT("默认（双击）"),
        SINGLE("单击朗读"),
        DOUBLE("双击朗读"),
        BLOCK("禁止朗读");

        final String label;

        Mode(String label) {
            this.label = label;
        }
    }

    record Target(String packageName, Mode mode) {}

    private final SharedPreferences preferences;
    private boolean hasOverrides;

    AppRules(Context context) {
        preferences = context.getSharedPreferences("app_rules", Context.MODE_PRIVATE);
        hasOverrides = !preferences.getAll().isEmpty();
    }

    SharedPreferences preferences() {
        return preferences;
    }

    void refresh() {
        hasOverrides = !preferences.getAll().isEmpty();
    }

    Mode mode(String packageName) {
        return Mode.valueOf(preferences.getString(packageName, Mode.DEFAULT.name()));
    }

    void setMode(String packageName, Mode mode) {
        SharedPreferences.Editor edit = preferences.edit();
        if (mode == Mode.DEFAULT) {
            edit.remove(packageName);
        } else {
            edit.putString(packageName, mode.name());
        }
        edit.apply();
        refresh();
    }

    Target currentTarget() {
        if (!hasOverrides) return new Target(null, Mode.DOUBLE);

        String packageName = ForegroundAppService.focusedPackage();
        if (packageName == null) return new Target(null, Mode.BLOCK);
        Mode configured = mode(packageName);
        return new Target(packageName, configured == Mode.DEFAULT ? Mode.DOUBLE : configured);
    }
}
