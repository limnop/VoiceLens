package com.voicelens;

import android.content.Context;
import android.content.SharedPreferences;

final class ChatGptOperations {
    enum Action {
        NONE("无操作"),
        LATEST("朗读最近已完成回复"),
        NEXT("朗读下一次回复"),
        CONTINUOUS("开启持续监听"),
        STOP("停止朗读或监听");

        final String label;

        Action(String label) {
            this.label = label;
        }
    }

    record Bindings(Action single, Action twice, Action triple) {
        static final Bindings DEFAULT = new Bindings(Action.LATEST, Action.NEXT, Action.CONTINUOUS);
        static final Bindings DISABLED = new Bindings(Action.NONE, Action.NONE, Action.NONE);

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

        static Bindings decode(String stored) {
            String[] parts = stored.split(",", -1);
            if (parts.length != 3) return DISABLED;
            try {
                return new Bindings(decodeAction(parts[0]), decodeAction(parts[1]), decodeAction(parts[2]));
            } catch (IllegalArgumentException invalid) {
                return DISABLED;
            }
        }

        private static Action decodeAction(String stored) {
            return "CLIPBOARD".equals(stored) ? Action.NONE : Action.valueOf(stored);
        }

        static Bindings fromLegacy(String mode, String conversation) {
            if (mode == null && conversation == null) return DEFAULT;
            if ("BLOCK".equals(mode)) return DISABLED;
            Action action = switch (conversation == null ? "OFF" : conversation) {
                case "NEXT" -> Action.NEXT;
                case "CONTINUOUS" -> Action.CONTINUOUS;
                default -> Action.NONE;
            };
            return "SINGLE".equals(mode) ? new Bindings(action, Action.NONE, Action.NONE)
                    : new Bindings(Action.STOP, action, Action.NONE);
        }
    }

    private static final String BINDINGS = "operations:" + ConversationSource.CHATGPT_PACKAGE;
    private static final String LEGACY_CONVERSATION = "conversation:" + ConversationSource.CHATGPT_PACKAGE;
    private final SharedPreferences preferences;

    ChatGptOperations(Context context) {
        preferences = context.getSharedPreferences("app_rules", Context.MODE_PRIVATE);
    }

    SharedPreferences preferences() {
        return preferences;
    }

    Bindings bindings() {
        String stored = preferences.getString(BINDINGS, null);
        return stored != null ? Bindings.decode(stored) : Bindings.fromLegacy(
                preferences.getString(ConversationSource.CHATGPT_PACKAGE, null),
                preferences.getString(LEGACY_CONVERSATION, null));
    }

    void save(Bindings bindings) {
        preferences.edit()
                .remove(ConversationSource.CHATGPT_PACKAGE)
                .remove(LEGACY_CONVERSATION)
                .putString(BINDINGS, bindings.encode())
                .apply();
    }
}
