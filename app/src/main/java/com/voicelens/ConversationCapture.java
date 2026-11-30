package com.voicelens;

import android.app.UiAutomation;
import android.os.Build;
import android.os.HandlerThread;
import android.os.Looper;
import android.view.accessibility.AccessibilityNodeInfo;

import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.concurrent.ScheduledFuture;

final class ConversationCapture implements AutoCloseable {
    final long token;
    ScheduledFuture<?> expiry;
    private final String packageName;
    private final ConversationSource source = new ConversationSource();
    private final HandlerThread thread = new HandlerThread("VoiceLensConversation");
    private UiAutomation automation;
    private Method disconnect;
    private Method legacyClearCache;
    private Method legacyClient;
    private int legacyConnectionId;

    ConversationCapture(long token, String packageName) {
        this.token = token;
        this.packageName = packageName;
    }

    void connect() throws ReflectiveOperationException {
        // Runs in the Shizuku shell process. The uiautomator command's wrapper initializes
        // its own main looper, so construct its platform connection on a dedicated looper.
        Class<?> connection = Class.forName("android.app.UiAutomationConnection");
        Class<?> connectionInterface = Class.forName("android.app.IUiAutomationConnection");
        Constructor<UiAutomation> constructor = UiAutomation.class.getConstructor(
                Looper.class, connectionInterface);
        Method connect = UiAutomation.class.getMethod("connect", int.class);
        disconnect = UiAutomation.class.getMethod("disconnect");
        if (Looper.getMainLooper() == null) Looper.prepareMainLooper();
        thread.start();
        automation = constructor.newInstance(thread.getLooper(), connection.getConstructor().newInstance());
        connect.invoke(automation, UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES);
        if (Build.VERSION.SDK_INT < 34) {
            Class<?> client = Class.forName("android.view.accessibility.AccessibilityInteractionClient");
            legacyClient = client.getMethod("getInstance");
            if (Build.VERSION.SDK_INT == 33) {
                legacyClearCache = client.getMethod("clearCache", int.class);
                legacyConnectionId = (int) UiAutomation.class.getMethod("getConnectionId").invoke(automation);
            } else {
                legacyClearCache = client.getMethod("clearCache");
            }
        }
    }

    String snapshot() throws org.json.JSONException, ReflectiveOperationException {
        if (Build.VERSION.SDK_INT >= 34) {
            automation.clearCache();
        } else {
            Object client = legacyClient.invoke(null);
            if (Build.VERSION.SDK_INT == 33) legacyClearCache.invoke(client, legacyConnectionId);
            else legacyClearCache.invoke(client);
        }
        AccessibilityNodeInfo root = automation.getRootInActiveWindow();
        if (root == null) return ConversationFrame.RETRY;
        try {
            CharSequence owner = root.getPackageName();
            if (owner == null) return ConversationFrame.RETRY;
            if (!packageName.contentEquals(owner)) return ConversationFrame.LEFT;
            return ConversationFrame.encode(source.read(root));
        } finally {
            root.recycle();
        }
    }

    @Override public void close() {
        if (expiry != null) expiry.cancel(false);
        try {
            if (automation != null) disconnect.invoke(automation);
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            // A connection that failed to register has nothing to disconnect.
        } finally {
            if (thread.isAlive()) thread.quitSafely();
        }
    }

    static boolean isBusy(Throwable error) {
        Throwable cause = error instanceof InvocationTargetException ? error.getCause() : error;
        return cause instanceof IllegalStateException && cause.getMessage() != null
                && cause.getMessage().contains("already registered");
    }
}
