package com.voicelens;

import org.junit.Test;

import static com.voicelens.AppRules.Action.*;
import static com.voicelens.AppRules.Operations;
import static org.junit.Assert.*;

public final class AppOperationsTest {
    @Test public void chatPresetBindsThreeIndependentActions() {
        Operations rules = Operations.decode(Operations.CHATGPT.encode());
        assertEquals(LATEST, rules.action(1));
        assertEquals(NEXT, rules.action(2));
        assertEquals(CONTINUOUS, rules.action(3));
        assertTrue(rules.hasBindingAfter(1));
        assertTrue(rules.hasBindingAfter(2));
        assertFalse(rules.hasBindingAfter(3));
    }

    @Test public void defaultWaitsOnlyForDoubleTap() {
        assertEquals(STOP, Operations.DEFAULT.action(1));
        assertTrue(Operations.DEFAULT.hasBindingAfter(1));
        assertEquals(CLIPBOARD, Operations.DEFAULT.action(2));
        assertFalse(Operations.DEFAULT.hasBindingAfter(2));
    }

    @Test public void legacySingleDoubleAndBlockedSettingsAreRetained() {
        assertEquals(new Operations(NEXT, NONE, NONE), Operations.fromLegacy("SINGLE", "NEXT"));
        assertEquals(new Operations(STOP, CONTINUOUS, NONE), Operations.fromLegacy("DOUBLE", "CONTINUOUS"));
        assertEquals(Operations.DEFAULT, Operations.fromLegacy("DEFAULT", "OFF"));
        assertEquals(Operations.DISABLED, Operations.fromLegacy("BLOCK", "NEXT"));
    }

    @Test public void corruptSettingsDoNotTriggerSpeech() {
        assertEquals(Operations.DISABLED, Operations.decode("CLIPBOARD,,NEXT"));
    }
}
