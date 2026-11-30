package com.voicelens;

import android.app.Activity;
import android.app.ActivityManager;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.PowerManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

final class RuntimePanel {
    private final Activity activity;
    private final SharedPreferences prefs;
    private final ShizukuBridge bridge;
    private final Button connection;
    private final Switch keepAlive;
    private final TextView runtimeStatus;
    private final Runnable connectionChanged = this::refreshConnection;
    private boolean updatingKeepAlive;
    private boolean renderingSwitch;

    RuntimePanel(Activity activity, LinearLayout panel) {
        this.activity = activity;
        prefs = RuntimePreferences.get(activity);
        bridge = ShizukuBridge.get(activity);

        connection = new Button(activity);
        connection.setAllCaps(false);
        connection.setOnClickListener(view -> bridge.connect(activity));
        panel.addView(connection);

        Switch hideRecents = new Switch(activity);
        hideRecents.setText("隐藏后台卡片");
        hideRecents.setChecked(prefs.getBoolean(RuntimePreferences.HIDE_RECENTS, false));
        hideRecents.setOnCheckedChangeListener((button, checked) -> {
            prefs.edit().putBoolean(RuntimePreferences.HIDE_RECENTS, checked).apply();
            applyRecents();
        });
        panel.addView(hideRecents);

        keepAlive = new Switch(activity);
        keepAlive.setText("增强悬浮球保活");
        keepAlive.setOnCheckedChangeListener((button, checked) -> {
            if (!renderingSwitch) updateKeepAlive(checked);
        });
        panel.addView(keepAlive);

        runtimeStatus = new TextView(activity);
        panel.addView(runtimeStatus);
        renderKeepAlive();
        refreshConnection();
    }

    void start() {
        applyRecents();
        bridge.addListener(connectionChanged);
        bridge.refresh();
    }

    void stop() {
        bridge.removeListener(connectionChanged);
    }

    private void applyRecents() {
        boolean hide = prefs.getBoolean(RuntimePreferences.HIDE_RECENTS, false);
        for (ActivityManager.AppTask task : activity.getSystemService(ActivityManager.class).getAppTasks()) {
            try {
                task.setExcludeFromRecents(hide);
            } catch (IllegalArgumentException | SecurityException error) {
                // A task can disappear while the system is applying a recent-task change.
            }
        }
    }

    private void refreshConnection() {
        ShizukuBridge.State state = bridge.state();
        connection.setText(switch (state) {
            case STOPPED -> "打开 Shizuku";
            case UPDATE_REQUIRED -> "更新 Shizuku";
            case NEED_PERMISSION -> "授权 Shizuku";
            case CONNECTING -> "连接 Shizuku";
            case READY -> "Shizuku 已连接";
        });
        connection.setEnabled(state != ShizukuBridge.State.READY);
        renderKeepAlive();
    }

    private void renderKeepAlive() {
        renderingSwitch = true;
        boolean enabled = prefs.getBoolean(RuntimePreferences.KEEP_ALIVE, false);
        keepAlive.setChecked(enabled);
        keepAlive.setEnabled(!updatingKeepAlive);
        renderingSwitch = false;
        runtimeStatus.setText(enabled
                ? (batteryExempt() ? "已排除系统电池休眠限制。厂商仍可能结束后台进程。"
                        : "系统电池白名单已失效。可关闭后重新启用。")
                : "启用后经 Shizuku 将 VoiceLens 加入系统电池白名单。");
    }

    private boolean batteryExempt() {
        return activity.getSystemService(PowerManager.class)
                .isIgnoringBatteryOptimizations(activity.getPackageName());
    }

    private void updateKeepAlive(boolean enabled) {
        boolean owned = prefs.getBoolean(RuntimePreferences.MANAGED_EXEMPTION, false);
        if (!enabled && (!owned || !batteryExempt())) {
            saveKeepAlive(false, false);
            return;
        }
        if (bridge.state() != ShizukuBridge.State.READY) {
            Toast.makeText(activity, "请先连接并授权 Shizuku", Toast.LENGTH_SHORT).show();
            renderKeepAlive();
            return;
        }
        if (enabled && batteryExempt()) {
            saveKeepAlive(true, owned);
            return;
        }

        updatingKeepAlive = true;
        renderKeepAlive();
        bridge.setBatteryExemption(enabled, result -> {
            updatingKeepAlive = false;
            if (result && batteryExempt() == enabled) {
                saveKeepAlive(enabled, enabled);
            } else {
                Toast.makeText(activity, "系统未更新电池白名单，请检查 Shizuku", Toast.LENGTH_SHORT).show();
                renderKeepAlive();
            }
        });
    }

    private void saveKeepAlive(boolean enabled, boolean owned) {
        prefs.edit().putBoolean(RuntimePreferences.KEEP_ALIVE, enabled)
                .putBoolean(RuntimePreferences.MANAGED_EXEMPTION, owned).apply();
        if (BubbleService.isRunning()) {
            activity.startService(new Intent(activity, BubbleService.class));
        }
        renderKeepAlive();
    }
}
