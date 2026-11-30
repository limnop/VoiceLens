package com.voicelens;

import android.os.Build;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

public final class VoiceLensShell extends IVoiceLensShell.Stub {
    private final ScheduledThreadPoolExecutor expiry = new ScheduledThreadPoolExecutor(1);
    private ConversationCapture conversation;

    public VoiceLensShell() {}

    @Override public void destroy() {
        System.exit(0);
    }

    @Override public String focusedPackage() {
        boolean legacy = Build.VERSION.SDK_INT < 29;
        String dump = run("/system/bin/dumpsys", "-t", "1", "window", legacy ? "windows" : "displays");
        return dump == null ? null : WindowFocus.packageName(dump, legacy);
    }

    @Override public boolean setBatteryExemption(boolean enabled) {
        return run("/system/bin/cmd", "deviceidle", "whitelist",
                enabled ? "+com.voicelens" : "-com.voicelens") != null;
    }

    @Override public synchronized String openConversation(long token, String packageName) {
        if (!ConversationSource.supports(packageName)) return ConversationFrame.FAILED;
        if (conversation != null) closeConversation(conversation.token);
        if (!packageName.equals(focusedPackage())) return ConversationFrame.LEFT;
        ConversationCapture capture = new ConversationCapture(token, packageName);
        long identity = android.os.Binder.clearCallingIdentity();
        try {
            capture.connect();
            conversation = capture;
            return captureConversation(token);
        } catch (ReflectiveOperationException | RuntimeException error) {
            capture.close();
            return ConversationCapture.isBusy(error) ? ConversationFrame.BUSY : ConversationFrame.FAILED;
        } finally {
            android.os.Binder.restoreCallingIdentity(identity);
        }
    }

    @Override public synchronized String captureConversation(long token) {
        ConversationCapture capture = conversation;
        if (capture == null || capture.token != token) return ConversationFrame.FAILED;
        long identity = android.os.Binder.clearCallingIdentity();
        try {
            if (capture.expiry != null) capture.expiry.cancel(false);
            capture.expiry = expiry.schedule(() -> closeConversation(token), 10, TimeUnit.SECONDS);
            String result = capture.snapshot();
            if (ConversationFrame.LEFT.equals(result)) closeConversation(token);
            return result;
        } catch (org.json.JSONException | ReflectiveOperationException | RuntimeException error) {
            closeConversation(token);
            return ConversationFrame.FAILED;
        } finally {
            android.os.Binder.restoreCallingIdentity(identity);
        }
    }

    @Override public synchronized void closeConversation(long token) {
        if (conversation == null || conversation.token != token) return;
        long identity = android.os.Binder.clearCallingIdentity();
        try {
            conversation.close();
            conversation = null;
        } finally {
            android.os.Binder.restoreCallingIdentity(identity);
        }
    }

    private String run(String... command) {
        String[] bounded = new String[command.length + 2];
        bounded[0] = "/system/bin/timeout";
        bounded[1] = "2";
        System.arraycopy(command, 0, bounded, 2, command.length);
        Process process = null;
        try {
            process = new ProcessBuilder(bounded).redirectErrorStream(true).start();
            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
                StringBuilder output = new StringBuilder();
                String line;
                while ((line = reader.readLine()) != null) {
                    if (output.length() > 256 * 1024) return null;
                    output.append(line).append('\n');
                }
                return process.waitFor() == 0 ? output.toString() : null;
            }
        } catch (IOException error) {
            return null;
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            return null;
        } finally {
            if (process != null) process.destroy();
        }
    }
}
