package com.voicelens;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class WindowFocus {
    private static final Pattern DISPLAY = Pattern.compile("^\\s*Display: mDisplayId=(\\d+)\\b");
    private static final Pattern FOCUSED_WINDOW = Pattern.compile(
            "^\\s*mCurrentFocus=Window\\{\\S+ (u\\d+) ([A-Za-z0-9_.]+)/");
    private static final Pattern FOCUSED_APP = Pattern.compile(
            "^\\s*mFocusedApp=ActivityRecord\\{\\S+ (u\\d+) ([A-Za-z0-9_.]+)/");

    private WindowFocus() {}

    static String packageName(String dump, boolean legacy) {
        boolean defaultDisplay = legacy;
        String window = null;
        String app = null;
        for (String line : dump.split("\\r?\\n")) {
            Matcher display = DISPLAY.matcher(line);
            if (!legacy && display.find()) {
                if (defaultDisplay) break;
                defaultDisplay = "0".equals(display.group(1));
            }
            if (!defaultDisplay) continue;
            Matcher focusedWindow = FOCUSED_WINDOW.matcher(line);
            if (focusedWindow.find()) window = focusedWindow.group(1) + "/" + focusedWindow.group(2);
            Matcher focusedApp = FOCUSED_APP.matcher(line);
            if (focusedApp.find()) app = focusedApp.group(1) + "/" + focusedApp.group(2);
        }
        // A system overlay or a transition may have focus while the last activity is still listed.
        return window != null && window.equals(app) ? window.substring(window.indexOf('/') + 1) : null;
    }
}
