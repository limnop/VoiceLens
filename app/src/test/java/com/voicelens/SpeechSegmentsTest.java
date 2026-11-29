package com.voicelens;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class SpeechSegmentsTest {
    @Test public void usesParagraphBoundariesAndPreservesTextThroughFinalSegment() {
        String opening = "这是第一段的内容。".repeat(5) + "\n";
        String story = opening + "第二段没有标点".repeat(35) + "最后一句。";
        List<String> segments = split(story, 1f);
        assertEquals(opening, segments.get(0));
        assertEquals(story, String.join("", segments));
        assertTrue(segments.get(segments.size() - 1).endsWith("最后一句。"));
        assertTrue(segments.stream().allMatch(part -> part.length() <= 120));
    }

    @Test public void usesShorterSegmentsAtSlowSpeechRatesWithoutSplittingSurrogatePairs() {
        String story = "x" + "𠮷".repeat(100) + "结束";
        List<String> segments = split(story, 0.5f);
        assertTrue(segments.stream().allMatch(part -> part.length() <= 60));
        assertTrue(segments.stream().noneMatch(part ->
                Character.isLowSurrogate(part.charAt(0))
                        || Character.isHighSurrogate(part.charAt(part.length() - 1))));
        assertEquals(story, String.join("", segments));
    }

    @Test public void usesATighterBudgetForDenseTextAndDigits() {
        String compact = "四五六七八".repeat(18) + "1234567890".repeat(9);
        assertEquals(compact, String.join("", split(compact, 1f)));
        assertTrue(split(compact, 1f).stream().allMatch(part -> part.length() <= 60));
        assertTrue(split(compact, 0.5f).stream().allMatch(part -> part.length() <= 30));
    }

    @Test public void skipsBlankChunksAndStillEmitsTheFollowingText() {
        SpeechSegments segments = new SpeechSegments("\n　".repeat(190) + "末尾", 1f);
        assertEquals("末尾", segments.next().strip());
        assertNull(segments.next());
    }

    private static List<String> split(String text, float rate) {
        SpeechSegments segments = new SpeechSegments(text, rate);
        List<String> parts = new ArrayList<>();
        String part;
        while ((part = segments.next()) != null) parts.add(part);
        return parts;
    }
}
