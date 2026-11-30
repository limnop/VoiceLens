package com.voicelens;

import android.view.accessibility.AccessibilityNodeInfo;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/** Reads the assistant renderer and generation controls in ChatGPT for Android. */
final class ConversationSource {
    private static final String CHATGPT = "com.openai.chatgpt";
    // Class reported by the ChatGPT 1.2026.321 assistant renderer. User bubbles have
    // a separate native hierarchy. Fail closed when the renderer is unrecognized.
    private static final String ASSISTANT_RENDERER = "pie1";
    private static final int MAX_NODES = 3000;
    private static final int MAX_REPLY_CHARS = 48_000;
    private static final Set<String> STOP_GENERATING = new HashSet<>(Arrays.asList(
            "停止", "停止生成", "停止响应", "停止回答", "停止回覆", "生成を停止",
            "stop", "stop generating", "stop response", "stop generating response"));
    private static final Set<String> REPLY_ACTION = new HashSet<>(Arrays.asList(
            "朗读", "大声朗读", "読み上げ", "read aloud", "read response aloud"));

    private final Set<Integer> existing = new HashSet<>();
    private Reply previous;
    private Reply streaming;
    private int idleFrames;

    static boolean supports(String packageName) {
        return CHATGPT.equals(packageName);
    }

    ConversationTracker.Frame read(AccessibilityNodeInfo root) {
        Scan scan = new Scan();
        Branch branch = scan.visit(root, false, 0);
        Reply latest = branch.latest();
        Reply completed = branch.completed();
        if (scan.generating) {
            idleFrames = 0;
            existing.addAll(scan.finalized);
            // Anchor a reply only after observing growth. An older reply can enter
            // the viewport while the user scrolls during the new turn.
            if (latest != null && !existing.contains(latest.id()) &&
                    ((streaming != null && streaming.id() == latest.id()) || grows(previous, latest))) {
                streaming = latest;
            }
        } else {
            idleFrames++;
            // The composer can update before the actions beside the reply are laid out.
            if (latest != null && (completed == null || latest.id() != completed.id())
                    && extendsReply(streaming, latest)) {
                completed = latest;
            }
            existing.clear();
            existing.addAll(scan.renderers);
            if (streaming != null) {
                if (idleFrames >= 2 || scan.finalized.contains(streaming.id())) {
                    if (completed != null) existing.add(completed.id());
                    streaming = null;
                } else {
                    existing.remove(streaming.id());
                }
            }
        }
        previous = scan.generating ? latest : null;
        String liveText = scan.generating && latest != null && streaming != null
                && latest.id() == streaming.id() && !existing.contains(latest.id()) ? latest.text() : "";
        return new ConversationTracker.Frame(scan.generating, liveText, liveText.isEmpty() ? 0 : latest.id(),
                completed == null ? "" : completed.text(), completed == null ? 0 : completed.id());
    }

    private static boolean extendsReply(Reply before, Reply after) {
        return before != null && before.id() == after.id() && after.text().startsWith(before.text());
    }

    private static boolean grows(Reply before, Reply after) {
        return extendsReply(before, after) && after.text().length() > before.text().length();
    }

    private record Reply(int id, String text) {}

    private record Branch(Reply latest, Reply completed, boolean action) {
        private static final Branch EMPTY = new Branch(null, null, false);
    }

    private static final class Scan {
        final Set<Integer> renderers = new HashSet<>();
        final Set<Integer> finalized = new HashSet<>();
        boolean generating;
        int remaining = MAX_NODES;

        Branch visit(AccessibilityNodeInfo node, boolean inControl, int depth) {
            if (--remaining < 0 || depth > 110 || !node.isVisibleToUser() || node.isEditable()) {
                return Branch.EMPTY;
            }
            CharSequence cls = node.getClassName();
            if (cls != null && ASSISTANT_RENDERER.contentEquals(cls)) {
                StringBuilder text = new StringBuilder();
                readRenderedText(node, text, depth);
                if (text.length() == 0) return Branch.EMPTY;
                int id = node.hashCode();
                renderers.add(id);
                return new Branch(new Reply(id, text.toString()), null, false);
            }

            boolean click = inControl || node.isClickable();
            if (click && matches(STOP_GENERATING, node.getContentDescription(), node.getText())) {
                generating = true;
            }
            boolean action = click && matches(REPLY_ACTION, node.getContentDescription(), node.getText());
            Reply latest = null;
            Reply completed = null;
            for (int i = 0; remaining > 0 && i < node.getChildCount(); i++) {
                AccessibilityNodeInfo child = node.getChild(i);
                if (child == null) continue;
                Branch branch;
                try {
                    branch = visit(child, click, depth + 1);
                } finally {
                    child.recycle();
                }
                if (branch.latest() != null) latest = branch.latest();
                if (branch.completed() != null) completed = branch.completed();
                if (branch.action()) {
                    if (latest == null) action = true;
                    else {
                        completed = latest;
                        finalized.add(latest.id());
                    }
                }
            }
            return new Branch(latest, completed, action);
        }

        private void readRenderedText(AccessibilityNodeInfo node, StringBuilder text, int depth) {
            if (--remaining < 0 || depth > 110 || text.length() >= MAX_REPLY_CHARS || node.isEditable()) return;
            CharSequence cls = node.getClassName();
            CharSequence field = node.getText();
            if (cls != null && "android.widget.TextView".contentEquals(cls) && field != null) {
                String part = field.toString().trim();
                if (!part.isEmpty()) {
                    int available = MAX_REPLY_CHARS - text.length() - 1;
                    if (available > 0) {
                        if (text.length() != 0) text.append('\n');
                        text.append(part, 0, Math.min(part.length(), available));
                    }
                }
                return;
            }
            for (int i = 0; remaining > 0 && i < node.getChildCount(); i++) {
                AccessibilityNodeInfo child = node.getChild(i);
                if (child == null) continue;
                try {
                    readRenderedText(child, text, depth + 1);
                } finally {
                    child.recycle();
                }
            }
        }
    }

    private static boolean matches(Set<String> choices, CharSequence first, CharSequence second) {
        return (first != null && choices.contains(first.toString().trim().toLowerCase(Locale.ROOT)))
                || (second != null && choices.contains(second.toString().trim().toLowerCase(Locale.ROOT)));
    }
}
