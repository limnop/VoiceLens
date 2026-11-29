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
import android.util.Log;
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
        setPhase(BubbleView.Phase.IDLE);
        message("无法取得读取剪贴板所需的窗口焦点");
    };
    private final SharedPreferences.OnSharedPreferenceChangeListener settingsChanged =
            (preferences, key) -> updateBubble();
    private final SharedPreferences.OnSharedPreferenceChangeListener appRulesChanged =
            (preferences, key) -> refreshAppRules();
    private WindowManager windows;
    private WindowManager.LayoutParams layout;
    private BubbleView bubble;
    private SharedPreferences preferences;
    private QwenSpeech speech;
    private QwenSettings qwenSettings;
    private ReadingHandoff handoff;
    private BubbleView.Phase phase = BubbleView.Phase.IDLE;
    private AppRules appRules;
    private AppRules.Target gestureTarget;
    private boolean gestureBeganDuringReading;
    private boolean dragging;
    private float dragStartX;
    private float dragStartY;
    private int dragWindowX;
    private int dragWindowY;
    private int positionMargin;
    private int positionRangeX;
    private int positionRangeY;
    private long gestureTimestamp;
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
        appRules = new AppRules(this);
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
        setPhase(BubbleView.Phase.IDLE);
        bubble.setOnClickListener(view -> {
            if (phase == BubbleView.Phase.IDLE) {
                if (gestureTimestamp != 0) {
                    requestRead(gestureTimestamp);
                } else if (appRules.currentTarget().mode() != AppRules.Mode.BLOCK) {
                    requestRead(System.currentTimeMillis());
                }
            } else {
                stopReading();
            }
        });
        GestureDetector taps = new GestureDetector(overlayContext,
                new GestureDetector.SimpleOnGestureListener() {
                    @Override public boolean onDown(MotionEvent event) {
                        gestureBeganDuringReading = phase != BubbleView.Phase.IDLE;
                        gestureTarget = gestureBeganDuringReading ? null : appRules.currentTarget();
                        return true;
                    }

                    @Override public boolean onSingleTapUp(MotionEvent event) {
                        if (gestureBeganDuringReading && phase != BubbleView.Phase.IDLE) {
                            bubble.performClick();
                        } else {
                            triggerGesture(event, AppRules.Mode.SINGLE);
                        }
                        return true;
                    }

                    @Override public boolean onDoubleTapEvent(MotionEvent event) {
                        if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
                            triggerGesture(event, AppRules.Mode.DOUBLE);
                        }
                        return true;
                    }

                    @Override public void onLongPress(MotionEvent event) {
                        dragging = true;
                        dragStartX = event.getRawX();
                        dragStartY = event.getRawY();
                        dragWindowX = layout.x;
                        dragWindowY = layout.y;
                        bubble.setDragging(true);
                        vibrate(16, 64);
                    }
                });
        bubble.setOnTouchListener((view, event) -> {
            taps.onTouchEvent(event);
            if (dragging) {
                switch (event.getActionMasked()) {
                    case MotionEvent.ACTION_MOVE:
                        moveBubble(event);
                        break;
                    case MotionEvent.ACTION_UP:
                        moveBubble(event);
                        finishDrag();
                        break;
                    case MotionEvent.ACTION_CANCEL:
                    case MotionEvent.ACTION_POINTER_DOWN:
                        finishDrag();
                        break;
                    default:
                        break;
                }
            }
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
        speech = new QwenSpeech(new QwenSpeech.Listener() {
            @Override public void onPlaying() {
                setPhase(BubbleView.Phase.PLAYING);
            }

            @Override public void onFinished(boolean failed) {
                setPhase(BubbleView.Phase.IDLE);
                if (failed) signal(RED_WAVE);
            }
        });
        handoff = new ReadingHandoff(text -> text);
        preferences.registerOnSharedPreferenceChangeListener(settingsChanged);
        appRules.preferences().registerOnSharedPreferenceChangeListener(appRulesChanged);
        return START_NOT_STICKY;
    }

    private void triggerGesture(MotionEvent event, AppRules.Mode mode) {
        if (phase != BubbleView.Phase.IDLE || gestureTarget == null || gestureTarget.mode() != mode
                || !gestureTarget.equals(appRules.currentTarget())) return;
        gestureTimestamp = System.currentTimeMillis() - (SystemClock.uptimeMillis() - event.getEventTime());
        bubble.performClick();
        gestureTimestamp = 0;
    }

    private void refreshAppRules() {
        appRules.refresh();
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
                .setContentText("按应用规则触发剪贴板朗读")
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
        positionMargin = margin;
        positionRangeX = Math.max(0, width - size - 2 * margin);
        positionRangeY = Math.max(0, height - size - 2 * margin);
        if (!dragging) {
            layout.x = margin + Math.round(positionRangeX * preferences.getInt(X, DEFAULT_X) / 100f);
            layout.y = margin + Math.round(positionRangeY * preferences.getInt(Y, DEFAULT_Y) / 100f);
        }
        bubble.setAppearance(preferences.getInt(COLOR, DEFAULT_COLOR),
                preferences.getInt(OPACITY, DEFAULT_OPACITY) / 100f);
    }

    private void moveBubble(MotionEvent event) {
        layout.x = Math.max(positionMargin, Math.min(positionMargin + positionRangeX,
                dragWindowX + Math.round(event.getRawX() - dragStartX)));
        layout.y = Math.max(positionMargin, Math.min(positionMargin + positionRangeY,
                dragWindowY + Math.round(event.getRawY() - dragStartY)));
        windows.updateViewLayout(bubble, layout);
    }

    private void finishDrag() {
        dragging = false;
        bubble.setDragging(false);
        SharedPreferences.Editor editor = preferences.edit();
        if (positionRangeX > 0) {
            editor.putInt(X, Math.round((layout.x - positionMargin) * 100f / positionRangeX));
        }
        if (positionRangeY > 0) {
            editor.putInt(Y, Math.round((layout.y - positionMargin) * 100f / positionRangeY));
        }
        editor.apply();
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
        setPhase(BubbleView.Phase.PREPARING);
        tapTimestamp = timestamp;
        maxAgeSeconds = preferences.getInt(AGE, DEFAULT_AGE);
        awaitingFocus = true;
        layout.flags = WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                | WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM;
        windows.updateViewLayout(bubble, layout);
        main.postDelayed(focusTimeout, FOCUS_TIMEOUT_MS);
        if (bubble.hasWindowFocus()) readClipboard();
    }

    private void stopReading() {
        Log.d("VoiceLensSpeech", "Reading interrupted during " + phase);
        if (awaitingFocus) releaseFocus();
        speech.cancel();
        setPhase(BubbleView.Phase.IDLE);
    }

    private void setPhase(BubbleView.Phase phase) {
        this.phase = phase;
        bubble.setPhase(phase);
        bubble.setContentDescription(switch (phase) {
            case IDLE -> "朗读剪贴板";
            case PREPARING -> "正在预读，点按中断";
            case PLAYING -> "正在朗读，点按中断";
        });
    }

    private void readClipboard() {
        String playback;
        String apiKey;
        String host;
        boolean accepted = false;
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
            accepted = true;
        } catch (SecurityException error) {
            message("系统限制了剪贴板访问");
            return;
        } finally {
            releaseFocus();
            if (!accepted) setPhase(BubbleView.Phase.IDLE);
        }
        try {
            speech.read(playback, host, apiKey, qwenSettings.voice());
        } catch (RuntimeException error) {
            setPhase(BubbleView.Phase.IDLE);
            signal(RED_WAVE);
        }
    }

    private void signal(int color) {
        if (bubble == null || !bubble.isAttachedToWindow()) return;
        bubble.showRipple(color);
        vibrate(40, VibrationEffect.DEFAULT_AMPLITUDE);
    }

    private void vibrate(int duration, int amplitude) {
        Vibrator vibrator = getSystemService(Vibrator.class);
        if (vibrator != null && vibrator.hasVibrator()) {
            vibrator.vibrate(VibrationEffect.createOneShot(duration, amplitude),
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
        if (appRules != null) appRules.preferences().unregisterOnSharedPreferenceChangeListener(appRulesChanged);
        if (bubble != null) windows.removeViewImmediate(bubble);
        if (speech != null) speech.close();
        if (toast != null) toast.cancel();
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) {
        return null;
    }
}
