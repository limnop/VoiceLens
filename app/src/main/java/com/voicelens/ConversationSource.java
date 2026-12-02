package com.voicelens;

import android.view.accessibility.AccessibilityNodeInfo;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/** Reads the assistant renderer and generation controls in ChatGPT for Android. */
final class ConversationSource {
    static final String CHATGPT_PACKAGE = "com.openai.chatgpt";
    // ChatGPT reports an obfuscated class name for the native assistant renderer.
    // User bubbles use a separate Compose text hierarchy.
    private static final String ASSISTANT_RENDERER_321 = "pie1";
    private static final String ASSISTANT_RENDERER_328 = "wfg1";
    private static final String VIEW = "android.view.View";
    private static final String TEXT_VIEW = "android.widget.TextView";
    private static final int MAX_NODES = 3000;
    private static final int MAX_REPLY_CHARS = 48_000;
    private static final Set<String> STOP_GENERATING = new HashSet<>(Arrays.asList(
            "停止", "停止生成", "停止响应", "停止回答", "停止回覆", "生成を停止",
            "stop", "stop generating", "stop response", "stop generating response"));
    private static final Set<String> REPLY_ACTION = new HashSet<>(Arrays.asList(
            "朗读", "大声朗读", "読み上げ", "read aloud", "read response aloud"));
    private static final Set<String> WORK_PROGRESS = new HashSet<>(Arrays.asList(
            "处理中", "處理中", "processing"));

    private final Set<Integer> existing = new HashSet<>();
    private Reply previous;
    private Reply streaming;
    private int idleFrames;

    ConversationTracker.Frame read(AccessibilityNodeInfo root) {
        Scan scan = new Scan(previous);
        Branch branch = scan.visit(root, false, 0, null);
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

    private static final class ComposeRow {
        final StringBuilder text = new StringBuilder();
        boolean prompt;
        boolean readAloud;
    }

    private static final class Scan {
        final Set<Integer> renderers = new HashSet<>();
        final Set<Integer> finalized = new HashSet<>();
        final Reply previous;
        boolean generating;
        int remaining = MAX_NODES;

        Scan(Reply previous) {
            this.previous = previous;
        }

        Branch visit(AccessibilityNodeInfo node, boolean inControl, int depth, ComposeRow row) {
            if (--remaining < 0 || depth > 110 || !node.isVisibleToUser() || node.isEditable()) {
                return Branch.EMPTY;
            }
            CharSequence cls = node.getClassName();
            if (cls != null && (ASSISTANT_RENDERER_321.contentEquals(cls)
                    || ASSISTANT_RENDERER_328.contentEquals(cls))) {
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
            if (row != null) {
                row.prompt |= !inControl && node.isClickable() && node.isLongClickable();
                row.readAloud |= action;
                if (!click && cls != null && TEXT_VIEW.contentEquals(cls)) {
                    appendText(row.text, node.getText());
                }
            }
            // Work uses Compose message rows in the conversation's scrolling list.
            boolean messageList = row == null && !click && cls != null && VIEW.contentEquals(cls)
                    && node.isScrollable();
            boolean followsPrompt = false;
            Reply latest = null;
            Reply completed = null;
            for (int i = 0; remaining > 0 && i < node.getChildCount(); i++) {
                AccessibilityNodeInfo child = node.getChild(i);
                if (child == null) continue;
                Branch branch;
                try {
                    CharSequence childClass = messageList ? child.getClassName() : null;
                    ComposeRow item = messageList && childClass != null && VIEW.contentEquals(childClass)
                            ? new ComposeRow() : null;
                    branch = visit(child, click, depth + 1, item != null ? item : row);
                    if (item != null) {
                        branch = composeReply(child, item, followsPrompt, branch);
                        if (item.prompt) followsPrompt = true;
                        else if (branch.latest() != null) followsPrompt = false;
                    }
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

        private Branch composeReply(AccessibilityNodeInfo node, ComposeRow item, boolean followsPrompt,
                                    Branch branch) {
            if (branch.latest() != null || item.text.length() == 0 || item.prompt) return branch;
            int id = node.hashCode();
            boolean sameRow = previous != null && previous.id() == id;
            if (!item.readAloud && (!(followsPrompt || sameRow) || matches(WORK_PROGRESS, item.text, null))) {
                return branch;
            }
            Reply reply = new Reply(id, item.text.toString());
            renderers.add(id);
            if (item.readAloud) finalized.add(id);
            return new Branch(reply, item.readAloud ? reply : null, false);
        }

        private void readRenderedText(AccessibilityNodeInfo node, StringBuilder text, int depth) {
            if (--remaining < 0 || depth > 110 || text.length() >= MAX_REPLY_CHARS || node.isEditable()) return;
            CharSequence cls = node.getClassName();
            CharSequence field = node.getText();
            if (cls != null && TEXT_VIEW.contentEquals(cls) && field != null) {
                appendText(text, field);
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

    private static void appendText(StringBuilder text, CharSequence field) {
        if (field == null) return;
        String part = field.toString().trim();
        int available = MAX_REPLY_CHARS - text.length() - 1;
        if (part.isEmpty() || available <= 0) return;
        if (text.length() != 0) text.append('\n');
        text.append(part, 0, Math.min(part.length(), available));
    }

    private static boolean matches(Set<String> choices, CharSequence first, CharSequence second) {
        return (first != null && choices.contains(first.toString().trim().toLowerCase(Locale.ROOT)))
                || (second != null && choices.contains(second.toString().trim().toLowerCase(Locale.ROOT)));
    }
}
