package com.voicelens;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class WindowFocus {
    // Some builds append the next display header on the IME window line.
    private static final Pattern DISPLAY = Pattern.compile(
            "^\\s*(?:mInputMethodWindow=(?:null|Window\\{[^}]*\\})\\s+)?Display: mDisplayId=(\\d+)\\b");
    private static final String CHATGPT_COMPONENT = Pattern.quote(ConversationSource.CHATGPT_PACKAGE) + "/";
    private static final Pattern FOCUSED_WINDOW = Pattern.compile(
            "^mCurrentFocus=Window\\{\\S+ (u\\d+) " + CHATGPT_COMPONENT);
    private static final Pattern FOCUSED_APP = Pattern.compile(
            "^mFocusedApp=ActivityRecord\\{\\S+ (u\\d+) " + CHATGPT_COMPONENT);

    private WindowFocus() {}

    static boolean isChatGptFocused(String dump, boolean legacy) {
        boolean defaultDisplay = legacy;
        String windowUser = null;
        String appUser = null;
        for (String line : dump.split("\\r?\\n")) {
            Matcher display = DISPLAY.matcher(line);
            if (!legacy && display.find()) {
                if (defaultDisplay) break;
                defaultDisplay = "0".equals(display.group(1));
            }
            if (!defaultDisplay) continue;
            String entry = line.trim();
            if (entry.startsWith("mCurrentFocus=")) windowUser = chatGptUser(FOCUSED_WINDOW, entry);
            if (entry.startsWith("mFocusedApp=")) appUser = chatGptUser(FOCUSED_APP, entry);
        }
        // Overlays can have focus while the previous activity is still listed.
        return windowUser != null && windowUser.equals(appUser);
    }

    private static String chatGptUser(Pattern pattern, String entry) {
        Matcher matcher = pattern.matcher(entry);
        return matcher.find() ? matcher.group(1) : null;
    }
}
