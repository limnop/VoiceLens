package com.voicelens;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Turns changing UI snapshots into append-only speech for a single armed session. */
final class ConversationTracker {
    record Frame(boolean generating, String streamingReply, int streamingId, String completedReply, int completedId) {}
    record Update(List<String> segments, boolean replyStarted, boolean replyEnded) {}

    private static final int SOFT_SEGMENT_LENGTH = 160;
    private static final int MAX_SEGMENT_LENGTH = 280;
    private static final int MIN_RESTORED_PREFIX_LENGTH = 24;
    private static final Update EMPTY = new Update(Collections.emptyList(), false, false);
    private static final Update STARTED = new Update(Collections.emptyList(), true, false);

    private final boolean replaceOverlappingReplies;
    private boolean initialized;
    private boolean generating;
    private int idleFrames;
    private String baseline = "";
    private int baselineId;
    private String previous = "";
    private int streamingId;
    private int spoken;
    private boolean resumingReply;

    ConversationTracker(boolean replaceOverlappingReplies) {
        this.replaceOverlappingReplies = replaceOverlappingReplies;
    }

    boolean pause() {
        idleFrames = 0;
        resumingReply = generating && !previous.isEmpty();
        if (!resumingReply) generating = false;
        return resumingReply;
    }

    Update accept(Frame frame) {
        String completed = normalize(frame.completedReply());
        if (!initialized) {
            initialized = true;
            baseline = completed;
            baselineId = frame.completedId();
        }
        if (frame.generating()) {
            String current = normalize(frame.streamingReply());
            boolean differentRenderer = !previous.isEmpty() && !current.isEmpty()
                    && !sameReply(current, frame.streamingId());
            // The next generation can begin before a poll sees the previous turn finish.
            boolean replaced = replaceOverlappingReplies && differentRenderer && !current.startsWith(previous);
            boolean started = !generating || replaced;
            if (started) {
                generating = true;
                previous = "";
                streamingId = 0;
                spoken = 0;
                resumingReply = false;
            }
            idleFrames = 0;
            if (current.isEmpty()) return started ? STARTED : EMPTY;
            if (!started && differentRenderer && (resumingReply || !replaceOverlappingReplies)) return EMPTY;
            int stable = commonPrefix(previous, current);
            if (stable < spoken) return EMPTY;
            previous = current;
            streamingId = frame.streamingId();
            return new Update(consume(stable, false), started, false);
        }

        if (!generating) {
            baseline = completed;
            baselineId = frame.completedId();
            return EMPTY;
        }
        // The stop button can disappear one frame before the final reply actions appear.
        if (++idleFrames < 2) return EMPTY;
        boolean observed = !previous.isEmpty() && sameReply(completed, frame.completedId())
                && commonPrefix(previous, completed) >= Math.max(1, spoken);
        boolean fresh = frame.completedId() != baselineId || !completed.equals(baseline);
        if (!completed.isEmpty() && (observed || (previous.isEmpty() && fresh))) {
            previous = completed;
            List<String> tail = consume(previous.length(), true);
            finish(completed, frame.completedId());
            return new Update(tail, false, true);
        }
        if (idleFrames < 4) return EMPTY;
        // The reply may be stopped, hidden, or replaced. Never read an unconfirmed tail.
        boolean readPartOfReply = spoken > 0 || resumingReply;
        finish(completed, frame.completedId());
        return new Update(Collections.emptyList(), false, readPartOfReply);
    }

    private boolean sameReply(String text, int id) {
        // A recreated window can assign the same reply a different renderer ID.
        return id == streamingId || (resumingReply && previous.length() >= MIN_RESTORED_PREFIX_LENGTH
                && text.startsWith(previous));
    }

    private void finish(String completed, int completedId) {
        generating = false;
        idleFrames = 0;
        baseline = completed;
        baselineId = completedId;
        previous = "";
        streamingId = 0;
        spoken = 0;
        resumingReply = false;
    }

    private List<String> consume(int limit, boolean finalFrame) {
        List<String> segments = new ArrayList<>();
        int softEnd = spoken;
        for (int i = spoken; i < limit; ) {
            int character = previous.codePointAt(i);
            int end = i + Character.charCount(character);
            if (end > limit) break;
            if (Character.isWhitespace(character)) softEnd = end;
            boolean latinBoundary = (character == '.' || character == '!' || character == '?')
                    && end < limit && Character.isWhitespace(previous.charAt(end));
            boolean stop = latinBoundary || "。！？；\n".indexOf(character) >= 0;
            if (stop || end - spoken >= MAX_SEGMENT_LENGTH
                    || (softEnd > spoken && softEnd - spoken >= SOFT_SEGMENT_LENGTH)) {
                int split = !stop && softEnd - spoken >= SOFT_SEGMENT_LENGTH ? softEnd : end;
                addSegment(segments, split);
                softEnd = spoken;
                i = split;
            } else {
                i = end;
            }
        }
        if (finalFrame) addSegment(segments, limit);
        return segments;
    }

    private void addSegment(List<String> segments, int end) {
        String segment = previous.substring(spoken, end).trim();
        if (!segment.isEmpty()) segments.add(segment);
        spoken = end;
    }

    private static int commonPrefix(String first, String second) {
        int end = 0;
        int limit = Math.min(first.length(), second.length());
        while (end < limit && first.charAt(end) == second.charAt(end)) end++;
        return end;
    }

    private static String normalize(String text) {
        return text == null ? "" : text.replace("\r\n", "\n").replace('\r', '\n').trim();
    }
}
