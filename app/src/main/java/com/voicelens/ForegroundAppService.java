package com.voicelens;

import android.accessibilityservice.AccessibilityService;
import android.content.Intent;
import android.os.Build;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;

public final class ForegroundAppService extends AccessibilityService {
    private static ForegroundAppService connected;

    static boolean isConnected() {
        return connected != null;
    }

    static String focusedPackage() {
        ForegroundAppService service = connected;
        if (service == null) return null;
        try {
            for (AccessibilityWindowInfo window : service.getWindows()) {
                if (!window.isFocused() || window.getType() != AccessibilityWindowInfo.TYPE_APPLICATION) {
                    continue;
                }
                AccessibilityNodeInfo root = Build.VERSION.SDK_INT >= 33
                        ? window.getRoot(0) : window.getRoot();
                if (root == null || root.getPackageName() == null) return null;
                return root.getPackageName().toString();
            }
        } catch (SecurityException permissionChanged) {
            return null;
        }
        return null;
    }

    @Override protected void onServiceConnected() {
        connected = this;
    }

    @Override public boolean onUnbind(Intent intent) {
        if (connected == this) connected = null;
        return super.onUnbind(intent);
    }

    @Override public void onDestroy() {
        if (connected == this) connected = null;
        super.onDestroy();
    }

    @Override public void onAccessibilityEvent(AccessibilityEvent event) {}

    @Override public void onInterrupt() {}
}
