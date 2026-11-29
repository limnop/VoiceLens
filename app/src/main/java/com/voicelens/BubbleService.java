package com.voicelens;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.ClipData;
import android.content.ClipDescription;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ServiceInfo;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Insets;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.hardware.display.DisplayManager;
import android.media.AudioAttributes;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.provider.Settings;
import android.util.DisplayMetrics;
import android.view.Display;
import android.view.GestureDetector;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.view.WindowMetrics;
import android.widget.Toast;

import java.io.IOException;
import java.security.GeneralSecurityException;

import static com.voicelens.BubbleSettings.*;

public final class BubbleService extends Service {
    private static final String CHANNEL = "bubble";
    private static final String STOP = "com.voicelens.STOP";
    private static final int IDLE_FLAGS = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
            | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL;
    private static final long FOCUS_TIMEOUT_MS = 750;
    private static final int ORANGE_WAVE = 0xFFFF9D30;
    private static final int RED_WAVE = 0xFFFF454F;

    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable focusTimeout = () -> {
        releaseFocus();
        message("无法取得读取剪贴板所需的窗口焦点");
    };
    private final SharedPreferences.OnSharedPreferenceChangeListener settingsChanged =
            (preferences, key) -> updateBubble();
    private WindowManager windows;
    private WindowManager.LayoutParams layout;
    private BubbleView bubble;
    private SharedPreferences preferences;
    private QwenSpeech speech;
    private QwenSettings qwenSettings;
    private ReadingHandoff handoff;
    private long doubleTapTimestamp;
    private long tapTimestamp;
    private int maxAgeSeconds;
    private boolean awaitingFocus;
    private Toast toast;

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && STOP.equals(intent.getAction())) {
            stopSelf();
            return START_NOT_STICKY;
        }
        if (!Settings.canDrawOverlays(this)) {
            stopSelf();
            return START_NOT_STICKY;
        }
        if (bubble != null) return START_NOT_STICKY;

        Notification notification = notification();
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(1, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        } else {
            startForeground(1, notification);
        }

        preferences = preferences(this);
        Context overlayContext = this;
        if (Build.VERSION.SDK_INT >= 30) {
            Display display = getSystemService(DisplayManager.class).getDisplay(Display.DEFAULT_DISPLAY);
            overlayContext = createDisplayContext(display).createWindowContext(
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, null);
        }
        windows = overlayContext.getSystemService(WindowManager.class);
        layout = new WindowManager.LayoutParams(0, 0,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, IDLE_FLAGS,
                PixelFormat.TRANSLUCENT);
        layout.gravity = Gravity.TOP | Gravity.LEFT;
        layout.setTitle("VoiceLens");
        bubble = new BubbleView(overlayContext) {
            @Override public void onWindowFocusChanged(boolean hasWindowFocus) {
                super.onWindowFocusChanged(hasWindowFocus);
                if (hasWindowFocus && awaitingFocus) {
                    main.post(() -> {
                        if (awaitingFocus && hasWindowFocus()) readClipboard();
                    });
                }
            }
        };
        bubble.setSoundEffectsEnabled(false);
        bubble.setContentDescription("朗读剪贴板");
        bubble.setOnClickListener(view -> requestRead(
                doubleTapTimestamp == 0 ? System.currentTimeMillis() : doubleTapTimestamp));
        GestureDetector taps = new GestureDetector(overlayContext,
                new GestureDetector.SimpleOnGestureListener() {
                    @Override public boolean onDown(MotionEvent event) {
                        return true;
                    }

                    @Override public boolean onDoubleTapEvent(MotionEvent event) {
                        if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
                            doubleTapTimestamp = System.currentTimeMillis()
                                    - (SystemClock.uptimeMillis() - event.getEventTime());
                            bubble.performClick();
                            doubleTapTimestamp = 0;
                        }
                        return true;
                    }
                });
        bubble.setOnTouchListener((view, event) -> {
            taps.onTouchEvent(event);
            return true;
        });
        applyBubbleSettings();
        try {
            windows.addView(bubble, layout);
        } catch (WindowManager.BadTokenException | SecurityException error) {
            bubble = null;
            message("无法显示悬浮球，请检查悬浮窗权限");
            stopSelf();
            return START_NOT_STICKY;
        }
        qwenSettings = new QwenSettings(this);
        speech = new QwenSpeech(() -> signal(RED_WAVE));
        handoff = new ReadingHandoff(text -> text);
        preferences.registerOnSharedPreferenceChangeListener(settingsChanged);
        return START_NOT_STICKY;
    }

    private Notification notification() {
        NotificationManager manager = getSystemService(NotificationManager.class);
        manager.createNotificationChannel(new NotificationChannel(
                CHANNEL, "悬浮球", NotificationManager.IMPORTANCE_LOW));
        int flags = PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT;
        PendingIntent open = PendingIntent.getActivity(this, 0,
                new Intent(this, MainActivity.class), flags);
        PendingIntent stop = PendingIntent.getService(this, 1,
                new Intent(this, BubbleService.class).setAction(STOP), flags);
        return new Notification.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_voice)
                .setContentTitle("VoiceLens")
                .setContentText("双击悬浮球朗读刚复制的文本")
                .setContentIntent(open)
                .addAction(new Notification.Action.Builder(null, "关闭悬浮球", stop).build())
                .setOngoing(true)
                .build();
    }

    private void applyBubbleSettings() {
        int size = dp(bubble.getContext(), preferences.getInt(SIZE, DEFAULT_SIZE));
        int margin = dp(bubble.getContext(), 6);
        int width;
        int height;
        if (Build.VERSION.SDK_INT >= 30) {
            WindowMetrics metrics = windows.getCurrentWindowMetrics();
            Rect bounds = metrics.getBounds();
            Insets insets = metrics.getWindowInsets().getInsetsIgnoringVisibility(
                    WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            width = bounds.width() - insets.left - insets.right;
            height = bounds.height() - insets.top - insets.bottom;
        } else {
            DisplayMetrics metrics = new DisplayMetrics();
            windows.getDefaultDisplay().getMetrics(metrics);
            width = metrics.widthPixels;
            height = metrics.heightPixels;
        }
        layout.width = size;
        layout.height = size;
        layout.x = margin + Math.round(Math.max(0, width - size - 2 * margin)
                * preferences.getInt(X, DEFAULT_X) / 100f);
        layout.y = margin + Math.round(Math.max(0, height - size - 2 * margin)
                * preferences.getInt(Y, DEFAULT_Y) / 100f);
        bubble.setAppearance(preferences.getInt(COLOR, DEFAULT_COLOR),
                preferences.getInt(OPACITY, DEFAULT_OPACITY) / 100f);
    }

    private void updateBubble() {
        if (bubble == null) return;
        applyBubbleSettings();
        windows.updateViewLayout(bubble, layout);
    }

    @Override public void onConfigurationChanged(Configuration configuration) {
        super.onConfigurationChanged(configuration);
        updateBubble();
    }

    private void requestRead(long timestamp) {
        if (awaitingFocus || handoff == null) return;
        tapTimestamp = timestamp;
        maxAgeSeconds = preferences.getInt(AGE, DEFAULT_AGE);
        awaitingFocus = true;
        layout.flags = WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                | WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM;
        windows.updateViewLayout(bubble, layout);
        main.postDelayed(focusTimeout, FOCUS_TIMEOUT_MS);
        if (bubble.hasWindowFocus()) readClipboard();
    }

    private void readClipboard() {
        String playback;
        String apiKey;
        String host;
        String feedback = null;
        ClipboardManager clipboard = getSystemService(ClipboardManager.class);
        try {
            ClipDescription description = clipboard.getPrimaryClipDescription();
            if (description == null) {
                signal(Color.TRANSPARENT);
                return;
            }
            if (!isFresh(description) || !description.hasMimeType("text/*")) return;

            ClipData clip = clipboard.getPrimaryClip();
            if (clip == null || clip.getDescription().getTimestamp() != description.getTimestamp()) {
                return;
            }
            StringBuilder text = new StringBuilder();
            boolean hasTextItem = false;
            for (int i = 0; i < clip.getItemCount(); i++) {
                CharSequence item = clip.getItemAt(i).getText();
                if (item == null) continue;
                hasTextItem = true;
                if (item.toString().codePoints().allMatch(
                        character -> Character.isWhitespace(character) || Character.isSpaceChar(character))) {
                    continue;
                }
                if (text.length() != 0) text.append('\n');
                text.append(item);
            }
            if (text.length() == 0) {
                if (hasTextItem) signal(Color.TRANSPARENT);
                return;
            }

            try {
                playback = handoff.accept(text.toString());
            } catch (ReadingHandoff.ProcessingException | RuntimeException error) {
                signal(ORANGE_WAVE);
                return;
            }

            try {
                host = QwenSettings.normalizeHost(qwenSettings.host());
                apiKey = qwenSettings.readKey();
            } catch (GeneralSecurityException | IOException | RuntimeException error) {
                signal(RED_WAVE);
                return;
            }
            if (!QwenSettings.isValidKey(apiKey)) {
                signal(RED_WAVE);
                return;
            }
            ClipDescription current = clipboard.getPrimaryClipDescription();
            if (current == null || current.getTimestamp() != description.getTimestamp()) return;

            clipboard.clearPrimaryClip();
            ClipDescription afterClear = clipboard.getPrimaryClipDescription();
            if (afterClear != null && afterClear.getTimestamp() == description.getTimestamp()) {
                feedback = "无法清空当前剪贴板";
                return;
            }
        } catch (SecurityException error) {
            feedback = "系统限制了剪贴板访问";
            return;
        } finally {
            releaseFocus();
            if (feedback != null) message(feedback);
        }
        try {
            speech.read(playback, host, apiKey);
        } catch (RuntimeException error) {
            signal(RED_WAVE);
        }
    }

    private void signal(int color) {
        if (bubble == null || !bubble.isAttachedToWindow()) return;
        bubble.showRipple(color);
        Vibrator vibrator = getSystemService(Vibrator.class);
        if (vibrator != null && vibrator.hasVibrator()) {
            vibrator.vibrate(VibrationEffect.createOneShot(40, VibrationEffect.DEFAULT_AMPLITUDE),
                    new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION).build());
        }
    }

    private boolean isFresh(ClipDescription clip) {
        if (clip == null || clip.getTimestamp() <= 0) return false;
        long age = tapTimestamp - clip.getTimestamp();
        return age >= 0 && age <= maxAgeSeconds * 1000L;
    }

    private void releaseFocus() {
        awaitingFocus = false;
        main.removeCallbacks(focusTimeout);
        layout.flags = IDLE_FLAGS;
        if (bubble != null && bubble.isAttachedToWindow()) windows.updateViewLayout(bubble, layout);
    }

    private void message(String text) {
        if (toast != null) toast.cancel();
        toast = Toast.makeText(this, text, Toast.LENGTH_SHORT);
        toast.show();
    }

    @Override public void onDestroy() {
        main.removeCallbacksAndMessages(null);
        if (preferences != null) preferences.unregisterOnSharedPreferenceChangeListener(settingsChanged);
        if (bubble != null) windows.removeViewImmediate(bubble);
        if (speech != null) speech.close();
        if (toast != null) toast.cancel();
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) {
        return null;
    }
}
