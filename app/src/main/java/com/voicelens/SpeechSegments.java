package com.voicelens;

import java.text.BreakIterator;
import java.util.Locale;

final class SpeechSegments {
    private final String text;
    private final int limit;
    private final BreakIterator sentences = BreakIterator.getSentenceInstance(Locale.ROOT);
    private int offset;
    private int nextSentence;

    SpeechSegments(String text, float rate) {
        this.text = text;
        limit = Math.round(120 * Math.min(rate, 1f));
        sentences.setText(text);
        nextSentence = sentences.next();
    }

    String next() {
        while (offset < text.length()) {
            int end = segmentLimit();
            if (end < text.length()) end = boundary(end);
            String segment = text.substring(offset, end);
            offset = end;
            if (segment.codePoints().anyMatch(c -> !Character.isWhitespace(c) && !Character.isSpaceChar(c))) {
                return segment;
            }
        }
        return null;
    }

    private int segmentLimit() {
        int end = offset;
        int remaining = limit;
        while (end < text.length() && remaining > 0) {
            int character = text.codePointAt(end);
            int units = Character.charCount(character);
            Character.UnicodeScript script = Character.UnicodeScript.of(character);
            if (Character.isDigit(character) || script == Character.UnicodeScript.HAN
                    || script == Character.UnicodeScript.HIRAGANA
                    || script == Character.UnicodeScript.KATAKANA
                    || script == Character.UnicodeScript.HANGUL) {
                // Compact writing systems and digits carry more spoken syllables per character.
                units = 2;
            }
            if (units > remaining) break;
            remaining -= units;
            end += Character.charCount(character);
        }
        return end;
    }

    private int boundary(int end) {
        int longestLength = end - offset;
        int preferredStart = offset + longestLength / 3;
        int sentence = BreakIterator.DONE;
        while (nextSentence != BreakIterator.DONE && nextSentence <= end) {
            sentence = nextSentence;
            nextSentence = sentences.next();
        }
        for (int cursor = end; cursor >= preferredStart; cursor--) {
            char character = text.charAt(cursor - 1);
            if (cursor == sentence || character == '\n' || character == '\r'
                    || "。！？!?".indexOf(character) >= 0) {
                return cursor;
            }
        }

        int space = -1;
        for (int cursor = end; cursor >= offset + longestLength / 2; cursor--) {
            char character = text.charAt(cursor - 1);
            if ("，、；：,;:".indexOf(character) >= 0) return cursor;
            if (space < 0 && Character.isWhitespace(character)) space = cursor;
        }
        return space > 0 ? space : end;
    }
}
