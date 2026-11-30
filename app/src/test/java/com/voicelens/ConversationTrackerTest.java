package com.voicelens;

import org.junit.Test;

import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public final class ConversationTrackerTest {
    @Test public void ignoresExistingReplyAndStreamsStableSentencesInOrder() {
        ConversationTracker tracker = new ConversationTracker(true);
        assertEquals(List.of(), tracker.accept(idle("Old reply")).segments());
        assertEquals(List.of(), tracker.accept(active("A first sentence. A", "Old reply")).segments());
        assertEquals(List.of("A first sentence."), tracker.accept(
                active("A first sentence. A second sentence. Tail", "Old reply")).segments());
        assertEquals(List.of("A second sentence."), tracker.accept(
                active("A first sentence. A second sentence. Tail without punctuation", "Old reply")).segments());

        assertFalse(tracker.accept(idle("Old reply")).replyEnded());
        String finalText = "A first sentence. A second sentence. Tail without punctuation";
        ConversationTracker.Update finalUpdate = tracker.accept(idle(finalText));
        assertTrue(finalUpdate.replyEnded());
        assertEquals(List.of("Tail without punctuation"), finalUpdate.segments());
        assertEquals(List.of(), tracker.accept(idle(finalText)).segments());
    }

    @Test public void observesShortReplyAndThenCanListenForAnother() {
        ConversationTracker tracker = new ConversationTracker(true);
        tracker.accept(idle("Old reply"));
        tracker.accept(active("", "Old reply"));
        tracker.accept(idle("Yes"));
        ConversationTracker.Update first = tracker.accept(idle("Yes"));
        assertTrue(first.replyEnded());
        assertEquals(List.of("Yes"), first.segments());

        tracker.accept(active("你好。正在", "Yes"));
        assertEquals(List.of("你好。"), tracker.accept(active("你好。正在继续。", "Yes")).segments());
        tracker.accept(idle("你好。正在继续。"));
        ConversationTracker.Update second = tracker.accept(idle("你好。正在继续。"));
        assertTrue(second.replyEnded());
        assertEquals(List.of("正在继续。"), second.segments());
    }

    @Test public void neverRestartsAfterCommittedPrefixRewrites() {
        ConversationTracker tracker = new ConversationTracker(true);
        tracker.accept(active("First. Next", ""));
        assertEquals(List.of("First."), tracker.accept(active("First. Next words", "")).segments());
        assertEquals(List.of(), tracker.accept(active("Rewritten. Next words", "")).segments());
        tracker.accept(idle("Rewritten. Next words"));
        assertEquals(List.of(), tracker.accept(idle("Rewritten. Next words")).segments());
        tracker.accept(idle("Rewritten. Next words"));
        ConversationTracker.Update last = tracker.accept(idle("Rewritten. Next words"));
        assertTrue(last.replyEnded());
        assertEquals(List.of(), last.segments());
    }

    @Test public void permitsATransientDisappearanceOfTheGenerateControl() {
        ConversationTracker tracker = new ConversationTracker(true);
        tracker.accept(idle("Prior"));
        tracker.accept(active("One. Start", "Prior"));
        assertFalse(tracker.accept(idle("Prior")).replyEnded());
        ConversationTracker.Update resumed = tracker.accept(active("One. Start again", "Prior"));
        assertEquals(List.of("One."), resumed.segments());
        assertFalse(resumed.replyStarted());
        tracker.accept(idle("One. Start again"));
        assertEquals(List.of("Start again"), tracker.accept(idle("One. Start again")).segments());
    }

    @Test public void announcesTheNextReplyBeforeItsTextIsAvailable() {
        ConversationTracker tracker = new ConversationTracker(true);
        tracker.accept(idle("Earlier reply"));
        assertTrue(tracker.accept(active("", "Earlier reply")).replyStarted());
        tracker.accept(idle("Reply still being played"));
        assertTrue(tracker.accept(idle("Reply still being played")).replyEnded());

        ConversationTracker.Update started = tracker.accept(active("", "Reply still being played"));
        assertTrue(started.replyStarted());
        assertEquals(List.of(), started.segments());
        assertFalse(tracker.accept(active("", "Reply still being played")).replyStarted());
    }

    @Test public void announcesAReplacementWhenThePreviousFinishWasNotSampled() {
        ConversationTracker tracker = new ConversationTracker(true);
        tracker.accept(active("Old sentence. Ol", "Previous turn"));
        assertEquals(List.of("Old sentence."), tracker.accept(
                active("Old sentence. Old unread tail", "Previous turn")).segments());

        ConversationTracker.Frame newReply = new ConversationTracker.Frame(
                true, "New sentence. N", 2, "Old sentence. Old unread tail", 1);
        ConversationTracker.Update started = tracker.accept(newReply);
        assertTrue(started.replyStarted());
        assertEquals(List.of(), started.segments());
        ConversationTracker.Update continued = tracker.accept(new ConversationTracker.Frame(
                true, "New sentence. New ending", 2, "Old sentence. Old unread tail", 1));
        assertFalse(continued.replyStarted());
        assertEquals(List.of("New sentence."), continued.segments());
    }

    @Test public void oneShotDoesNotSwitchToAnOverlappingReply() {
        ConversationTracker tracker = new ConversationTracker(false);
        tracker.accept(active("Old sentence. O", "Prior"));
        tracker.accept(active("Old sentence. Old ending", "Prior"));
        ConversationTracker.Update overlapping = tracker.accept(
                new ConversationTracker.Frame(true, "New reply", 2, "Prior", 1));
        assertFalse(overlapping.replyStarted());
        assertEquals(List.of(), overlapping.segments());
    }

    @Test public void doesNotConsumeAnEmptyGenerationOrReplayItsPredecessor() {
        ConversationTracker tracker = new ConversationTracker(true);
        tracker.accept(idle("Previous reply"));
        tracker.accept(active("", "Previous reply"));
        for (int i = 0; i < 5; i++) {
            ConversationTracker.Update update = tracker.accept(idle("Previous reply"));
            assertFalse(update.replyEnded());
            assertEquals(List.of(), update.segments());
        }
    }

    @Test public void acceptsTheSameTextFromADifferentReply() {
        ConversationTracker tracker = new ConversationTracker(true);
        tracker.accept(idle("Yes"));
        tracker.accept(active("", "Yes"));
        ConversationTracker.Frame next = new ConversationTracker.Frame(false, "", 0, "Yes", 2);
        tracker.accept(next);
        assertEquals(List.of("Yes"), tracker.accept(next).segments());
    }

    @Test public void resumesOnlyTheUnreadTailAfterReturningToTheReply() {
        ConversationTracker tracker = new ConversationTracker(true);
        tracker.accept(idle("Previous reply"));
        String prefix = "The lantern is visible from the shore.";
        tracker.accept(active(prefix + " The", "Previous reply"));
        assertEquals(List.of(prefix), tracker.accept(active(prefix + " The tide", "Previous reply")).segments());
        assertTrue(tracker.pause());

        ConversationTracker.Frame restored =
                new ConversationTracker.Frame(false, "", 0, prefix + " The tide is low tonight.", 4);
        assertFalse(tracker.accept(restored).replyEnded());
        ConversationTracker.Update resumed = tracker.accept(restored);
        assertEquals(List.of("The tide is low tonight."), resumed.segments());
        assertTrue(resumed.replyEnded());
        assertEquals(List.of(), tracker.accept(restored).segments());
    }

    @Test public void ignoresRepliesCompletedWhileIdleAndAwayButListensForTheNextTurn() {
        ConversationTracker tracker = new ConversationTracker(true);
        tracker.accept(idle("Before leaving"));
        assertFalse(tracker.pause());
        assertEquals(List.of(), tracker.accept(idle("While away")).segments());
        tracker.accept(active("", "While away"));
        tracker.accept(idle("After returning"));
        assertEquals(List.of("After returning"), tracker.accept(idle("After returning")).segments());
    }

    private static ConversationTracker.Frame idle(String completed) {
        return new ConversationTracker.Frame(false, "", 0, completed, 1);
    }

    private static ConversationTracker.Frame active(String text, String completed) {
        return new ConversationTracker.Frame(true, text, 1, completed, 1);
    }
}
