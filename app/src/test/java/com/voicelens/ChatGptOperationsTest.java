package com.voicelens;

import org.junit.Test;

import static com.voicelens.ChatGptOperations.Action.*;
import static com.voicelens.ChatGptOperations.Bindings;
import static org.junit.Assert.*;

public final class ChatGptOperationsTest {
    @Test public void defaultBindsThreeIndependentActions() {
        Bindings bindings = Bindings.decode(Bindings.DEFAULT.encode());
        assertEquals(LATEST, bindings.action(1));
        assertEquals(NEXT, bindings.action(2));
        assertEquals(CONTINUOUS, bindings.action(3));
        assertTrue(bindings.hasBindingAfter(1));
        assertTrue(bindings.hasBindingAfter(2));
        assertFalse(bindings.hasBindingAfter(3));
    }

    @Test public void missingSettingsUseChatGptDefaults() {
        assertEquals(Bindings.DEFAULT, Bindings.fromLegacy(null, null));
    }

    @Test public void legacySingleDoubleAndBlockedSettingsAreRetained() {
        assertEquals(new Bindings(NEXT, NONE, NONE), Bindings.fromLegacy("SINGLE", "NEXT"));
        assertEquals(new Bindings(STOP, CONTINUOUS, NONE), Bindings.fromLegacy("DOUBLE", "CONTINUOUS"));
        assertEquals(new Bindings(STOP, NONE, NONE), Bindings.fromLegacy("DEFAULT", "OFF"));
        assertEquals(Bindings.DISABLED, Bindings.fromLegacy("BLOCK", "NEXT"));
    }

    @Test public void removedClipboardBindingDoesNotDiscardOtherActions() {
        assertEquals(new Bindings(STOP, NONE, CONTINUOUS), Bindings.decode("STOP,CLIPBOARD,CONTINUOUS"));
    }

    @Test public void corruptSettingsDoNotTriggerSpeech() {
        assertEquals(Bindings.DISABLED, Bindings.decode("NONE,,NEXT"));
    }
}
