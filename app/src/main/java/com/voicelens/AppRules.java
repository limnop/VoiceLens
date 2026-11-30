package com.voicelens;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.HashSet;
import java.util.Set;
import java.util.function.Consumer;

final class AppRules {
    enum Action {
        NONE("无操作"),
        CLIPBOARD("朗读剪贴板"),
        LATEST("朗读最近已完成回复"),
        NEXT("朗读下一次回复"),
        CONTINUOUS("开启持续监听"),
        STOP("停止朗读或监听");

        final String label;

        Action(String label) {
            this.label = label;
        }
    }

    record Operations(Action single, Action twice, Action triple) {
        static final Operations DEFAULT = new Operations(Action.STOP, Action.CLIPBOARD, Action.NONE);
        static final Operations DISABLED = new Operations(Action.NONE, Action.NONE, Action.NONE);
        static final Operations CHATGPT = new Operations(Action.LATEST, Action.NEXT, Action.CONTINUOUS);

        Action action(int count) {
            return switch (count) {
                case 1 -> single;
                case 2 -> twice;
                case 3 -> triple;
                default -> Action.NONE;
            };
        }

        boolean hasBindingAfter(int count) {
            return (count < 2 && twice != Action.NONE) || (count < 3 && triple != Action.NONE);
        }

        boolean contains(Action action) {
            return single == action || twice == action || triple == action;
        }

        Action firstReadingAction() {
            for (int i = 1; i <= 3; i++) {
                Action action = action(i);
                if (action != Action.NONE && action != Action.STOP) return action;
            }
            return Action.NONE;
        }

        String encode() {
            return single.name() + "," + twice.name() + "," + triple.name();
        }

        static Operations decode(String stored) {
            String[] parts = stored.split(",", -1);
            if (parts.length != 3) return DISABLED;
            try {
                return new Operations(Action.valueOf(parts[0]), Action.valueOf(parts[1]), Action.valueOf(parts[2]));
            } catch (IllegalArgumentException invalid) {
                return DISABLED;
            }
        }

        static Operations fromLegacy(String mode, String conversation) {
            if ("BLOCK".equals(mode)) return DISABLED;
            Action action = switch (conversation) {
                case "NEXT" -> Action.NEXT;
                case "CONTINUOUS" -> Action.CONTINUOUS;
                default -> Action.CLIPBOARD;
            };
            return "SINGLE".equals(mode) ? new Operations(action, Action.NONE, Action.NONE)
                    : new Operations(Action.STOP, action, Action.NONE);
        }
    }

    record Target(String packageName, Operations operations) {}

    private static final String OPERATIONS_PREFIX = "operations:";
    private static final String CONVERSATION_PREFIX = "conversation:";

    private final SharedPreferences preferences;
    private final ShizukuBridge shizuku;
    private boolean hasOverrides;

    AppRules(Context context) {
        shizuku = ShizukuBridge.get(context);
        preferences = context.getSharedPreferences("app_rules", Context.MODE_PRIVATE);
        refresh();
    }

    SharedPreferences preferences() {
        return preferences;
    }

    void refresh() {
        hasOverrides = !preferences.getAll().isEmpty();
    }

    Operations operations(String packageName) {
        String stored = preferences.getString(OPERATIONS_PREFIX + packageName, null);
        return stored == null ? Operations.fromLegacy(preferences.getString(packageName, "DEFAULT"),
                preferences.getString(CONVERSATION_PREFIX + packageName, "OFF")) : Operations.decode(stored);
    }

    Set<String> configuredPackages() {
        Set<String> packages = new HashSet<>();
        for (String key : preferences.getAll().keySet()) {
            packages.add(key.substring(key.indexOf(':') + 1));
        }
        return packages;
    }

    void setOperations(String packageName, Operations operations) {
        SharedPreferences.Editor edit = preferences.edit()
                .remove(packageName)
                .remove(CONVERSATION_PREFIX + packageName);
        if (Operations.DEFAULT.equals(operations)) {
            edit.remove(OPERATIONS_PREFIX + packageName);
        } else {
            edit.putString(OPERATIONS_PREFIX + packageName, operations.encode());
        }
        edit.apply();
        refresh();
    }

    void resolveTarget(Consumer<Target> callback) {
        if (!hasOverrides) {
            callback.accept(new Target(null, Operations.DEFAULT));
            return;
        }

        shizuku.focusedPackage(packageName -> callback.accept(packageName == null
                ? new Target(null, Operations.DISABLED) : new Target(packageName, operations(packageName))));
    }
}
