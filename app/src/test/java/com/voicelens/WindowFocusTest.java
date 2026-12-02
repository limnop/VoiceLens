package com.voicelens;

import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public final class WindowFocusTest {
    @Test public void acceptsChatGptOnlyOnDefaultDisplay() {
        String dump = "  Display: mDisplayId=0 (organized)\n"
                + "  mCurrentFocus=Window{abc u0 com.openai.chatgpt/.Dialog}\n"
                + "  mFocusedApp=ActivityRecord{xyz u0 com.openai.chatgpt/.Main t3}\n"
                + "  Display: mDisplayId=2\n"
                + "  mCurrentFocus=Window{xyz u0 com.android.settings/.Main}\n";
        assertTrue(WindowFocus.isChatGptFocused(dump, false));
        assertFalse(WindowFocus.isChatGptFocused(dump.replace("com.openai.chatgpt", "com.android.settings"), false));
        assertFalse(WindowFocus.isChatGptFocused(dump.replace("mDisplayId=0", "mDisplayId=1"), false));
        assertFalse(WindowFocus.isChatGptFocused(dump.replace("com.openai.chatgpt", "com.openai.chatgpt.preview"), false));
    }

    @Test public void rejectsSystemWindowAndFocusFromAnotherUser() {
        String dump = "  Display: mDisplayId=0\n"
                + "  mCurrentFocus=Window{abc u0 NotificationShade}\n"
                + "  mFocusedApp=ActivityRecord{xyz u0 com.openai.chatgpt/.Main t3}\n";
        assertFalse(WindowFocus.isChatGptFocused(dump, false));
        assertFalse(WindowFocus.isChatGptFocused(dump.replace("u0 NotificationShade",
                "u10 com.openai.chatgpt/.Main"), false));
    }

    @Test public void readsDisplayHeaderAppendedToImeWindowLine() {
        String dump = "  Display: mDisplayId=6\n"
                + "  mCurrentFocus=null\n"
                + "  mFocusedApp=null\n"
                + "  mInputMethodWindow=null  Display: mDisplayId=0 (organized)\n"
                + "  mCurrentFocus=Window{abc u0 com.openai.chatgpt/.MainActivity}\n"
                + "  mFocusedApp=ActivityRecord{xyz u0 com.openai.chatgpt/.MainActivity t3}\n"
                + "  mInputMethodWindow=Window{def u0 InputMethod}  Display: mDisplayId=2\n"
                + "  mCurrentFocus=Window{ghi u0 com.android.settings/.Main}\n"
                + "  mFocusedApp=ActivityRecord{jkl u0 com.android.settings/.Main t4}\n";
        assertTrue(WindowFocus.isChatGptFocused(dump, false));
    }

    @Test public void usesGlobalFocusForAndroidNine() {
        String dump = "  mCurrentFocus=Window{abc u0 com.openai.chatgpt/.Main}\n"
                + "  mFocusedApp=ActivityRecord{xyz u0 com.openai.chatgpt/.Main t3}\n";
        assertTrue(WindowFocus.isChatGptFocused(dump, true));
        assertFalse(WindowFocus.isChatGptFocused(dump, false));
    }
}
