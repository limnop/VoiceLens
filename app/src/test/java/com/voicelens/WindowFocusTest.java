package com.voicelens;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

public final class WindowFocusTest {
    @Test public void returnsMatchingAppFromDefaultDisplay() {
        String dump = "  Display: mDisplayId=0 (organized)\n"
                + "  mCurrentFocus=Window{abc u0 com.example.reader/.Dialog}\n"
                + "  mFocusedApp=ActivityRecord{xyz u0 com.example.reader/.Main t3}\n"
                + "  Display: mDisplayId=2\n"
                + "  mCurrentFocus=Window{xyz u0 com.example.other/.Main}\n";
        assertEquals("com.example.reader", WindowFocus.packageName(dump, false));
    }

    @Test public void rejectsSystemWindowAndFocusFromAnotherUser() {
        String dump = "  Display: mDisplayId=0\n"
                + "  mCurrentFocus=Window{abc u0 NotificationShade}\n"
                + "  mFocusedApp=ActivityRecord{xyz u0 com.example.reader/.Main t3}\n";
        assertNull(WindowFocus.packageName(dump, false));
        assertNull(WindowFocus.packageName(dump.replace("u0 NotificationShade",
                "u10 com.example.reader/.Main"), false));
    }

    @Test public void usesGlobalFocusForAndroidNine() {
        String dump = "  mCurrentFocus=Window{abc u0 com.example.reader/.Main}\n"
                + "  mFocusedApp=ActivityRecord{xyz u0 com.example.reader/.Main t3}\n";
        assertEquals("com.example.reader", WindowFocus.packageName(dump, true));
        assertNull(WindowFocus.packageName(dump, false));
    }
}
