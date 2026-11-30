package com.voicelens;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.ClipData;
import android.content.ClipDescription;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.ServiceInfo;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Insets;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.hardware.display.DisplayManager;
import android.media.AudioAttributes;
import android.media.AudioDeviceCallback;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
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
import android.view.ViewConfiguration;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.view.WindowMetrics;
import android.widget.Toast;

import java.io.IOException;
import java.security.GeneralSecurityException;
import java.util.Collections;
import java.util.Set;

import static com.voicelens.BubbleSettings.*;

public final class BubbleService extends Service {
    private static final String CHANNEL = "bubble";
    private static final String STOP = "com.voicelens.STOP";
    private static final int BASE_FLAGS = WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
            | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN;
    private static final int IDLE_FLAGS = BASE_FLAGS | WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE;
    private static final long FOCUS_TIMEOUT_MS = 750;
    private static final long CONVERSATION_POLL_MS = 250;
    private static final long CONVERSATION_RESUME_POLL_MS = 750;
    private static final int ORANGE_WAVE = 0xFFFF9D30;
    private static final int RED_WAVE = 0xFFFF454F;

    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable commitTap = this::commitTap;
    private final Runnable focusTimeout = () -> {
        releaseFocus();
        setPhase(BubbleView.Phase.IDLE);
        signal(Color.TRANSPARENT);
        message("无法取得读取剪贴板所需的窗口焦点");
    };
    private final SharedPreferences.OnSharedPreferenceChangeListener settingsChanged = (preferences, key) -> {
        if (key == null || COLOR.equals(key) || OPACITY.equals(key)) updateAppearance();
        if (key == null || X.equals(key) || Y.equals(key) || PRECISE_X.equals(key)
                || PRECISE_Y.equals(key) || SIZE.equals(key)) updateBubblePosition();
    };
    private final SharedPreferences.OnSharedPreferenceChangeListener appRulesChanged =
            (preferences, key) -> refreshAppRules();
    private final SharedPreferences.OnSharedPreferenceChangeListener audioSettingsChanged =
            (preferences, key) -> {
                if (RuntimePreferences.HEADPHONES_ONLY.equals(key)) refreshHeadphoneMode();
            };
    private final AudioDeviceCallback audioDevices = new AudioDeviceCallback() {
        @Override public void onAudioDevicesAdded(AudioDeviceInfo[] added) {
            if (phase != BubbleView.Phase.IDLE && phase != BubbleView.Phase.PLAYING
                    && expectedHeadphones.isEmpty()) {
                expectedHeadphones = output.available(headphonesOnly());
            }
        }

        @Override public void onAudioDevicesRemoved(AudioDeviceInfo[] removed) {
            for (AudioDeviceInfo device : removed) {
                if (expectedHeadphones.contains(device.getId())) {
                    headphonesOffline(false);
                    return;
                }
            }
        }
    };
    private final BroadcastReceiver audioBecomingNoisy = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            if (AudioManager.ACTION_AUDIO_BECOMING_NOISY.equals(intent.getAction())
                    && !expectedHeadphones.isEmpty()) {
                headphonesOffline(false);
            }
        }
    };
    private WindowManager windows;
    private WindowManager.LayoutParams layout;
    private BubbleView bubble;
    private SharedPreferences preferences;
    private SharedPreferences runtimePreferences;
    private HeadphoneOutput output;
    private Set<Integer> expectedHeadphones = Collections.emptySet();
    private QwenSpeech speech;
    private QwenSettings qwenSettings;
    private ReadingHandoff handoff;
    private BubbleView.Phase phase = BubbleView.Phase.IDLE;
    private AppRules appRules;
    private Tap gestureTap;
    private Conversation conversation;
    private static boolean running;

    private static final class Tap {
        AppRules.Target initialTarget;
        int count;
        long lastUp;
        long timestamp;
        boolean awaitingUp;
        boolean committed;
    }

    private static final class Conversation {
        enum Capture { ACTIVE, PAUSED, DONE }

        final String packageName;
        final AppRules.Action action;
        final long token = SystemClock.elapsedRealtimeNanos();
        final ConversationTracker tracker;
        final StringBuilder pending = new StringBuilder();
        final String host;
        final String key;
        final QwenSettings.Voice voice;
        Capture capture = Capture.ACTIVE;
        boolean speaking;
        int missedFrames;

        Conversation(String packageName, AppRules.Action action, String host, String key, QwenSettings.Voice voice) {
            this.packageName = packageName;
            this.action = action;
            tracker = new ConversationTracker(action == AppRules.Action.CONTINUOUS);
            this.host = host;
            this.key = key;
            this.voice = voice;
        }

        BubbleView.Phase standby() {
            if (capture == Capture.PAUSED) return BubbleView.Phase.PAUSED;
            return switch (action) {
                case NEXT -> BubbleView.Phase.WAIT_NEXT;
                case CONTINUOUS -> BubbleView.Phase.LISTENING;
                default -> BubbleView.Phase.PREPARING;
            };
        }
    }

    static boolean isRunning() {
        return running;
    }
    private boolean dragging;
    private boolean positionUpdatePending;
    private float dragStartX;
    private float dragStartY;
    private int dragWindowX;
    private int dragWindowY;
    private int positionMargin;
    private int positionRangeX;
    private int positionRangeY;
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
        boolean keepAlive = RuntimePreferences.get(this).getBoolean(RuntimePreferences.KEEP_ALIVE, false);
        if (intent == null && !keepAlive) {
            stopSelf();
            return START_NOT_STICKY;
        }
        int restart = keepAlive ? START_STICKY : START_NOT_STICKY;
        if (bubble != null) return restart;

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
        layout.softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING;
        layout.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_NEVER;
        if (Build.VERSION.SDK_INT >= 30) {
            layout.setFitInsetsTypes(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            layout.setFitInsetsIgnoringVisibility(true);
        }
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
            clearTap();
            if (phase != BubbleView.Phase.IDLE) {
                stopReading();
                return;
            }

            long timestamp = System.currentTimeMillis();
            appRules.resolveTarget(target -> {
                if (gestureTap == null && phase == BubbleView.Phase.IDLE && bubble.isAttachedToWindow()) {
                    runAction(target, target.operations().firstReadingAction(), timestamp);
                }
            });
        });
        GestureDetector taps = new GestureDetector(overlayContext,
                new GestureDetector.SimpleOnGestureListener() {
                    @Override public boolean onDown(MotionEvent event) {
                        dragStartX = event.getRawX();
                        dragStartY = event.getRawY();
                        main.removeCallbacks(commitTap);
                        if (gestureTap == null || gestureTap.committed
                                || event.getEventTime() - gestureTap.lastUp > ViewConfiguration.getDoubleTapTimeout()) {
                            Tap tap = new Tap();
                            gestureTap = tap;
                            appRules.resolveTarget(target -> tap.initialTarget = target);
                        }
                        gestureTap.awaitingUp = true;
                        return true;
                    }

                    @Override public boolean onSingleTapUp(MotionEvent event) {
                        Tap tap = gestureTap;
                        if (tap == null || !tap.awaitingUp) return true;
                        tap.awaitingUp = false;
                        tap.count++;
                        tap.lastUp = event.getEventTime();
                        tap.timestamp = System.currentTimeMillis() - (SystemClock.uptimeMillis() - tap.lastUp);
                        if (tap.count == 3 || (tap.initialTarget != null
                                && !tap.initialTarget.operations().hasBindingAfter(tap.count))) {
                            commitTap();
                        } else {
                            main.postAtTime(commitTap, tap.lastUp + ViewConfiguration.getDoubleTapTimeout());
                        }
                        return true;
                    }

                    @Override public void onLongPress(MotionEvent event) {
                        clearTap();
                        dragging = true;
                        dragWindowX = layout.x;
                        dragWindowY = layout.y;
                        bubble.setDragging(true);
                        vibrate(16, 64);
                    }
                });
        taps.setOnDoubleTapListener(null);
        bubble.setOnTouchListener((view, event) -> {
            taps.onTouchEvent(event);
            if (event.getActionMasked() == MotionEvent.ACTION_CANCEL
                    || event.getActionMasked() == MotionEvent.ACTION_POINTER_DOWN
                    || (event.getActionMasked() == MotionEvent.ACTION_UP
                    && gestureTap != null && gestureTap.awaitingUp)) clearTap();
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
        updateAppearance();
        updateBubblePosition();
        try {
            windows.addView(bubble, layout);
        } catch (WindowManager.BadTokenException | SecurityException error) {
            bubble = null;
            message("无法显示悬浮球，请检查悬浮窗权限");
            stopSelf();
            return START_NOT_STICKY;
        }
        qwenSettings = new QwenSettings(this);
        output = new HeadphoneOutput(this);
        speech = new QwenSpeech(output, new QwenSpeech.Listener() {
            @Override public void onPlaying() {
                setPhase(BubbleView.Phase.PLAYING);
            }

            @Override public void onHeadphoneRoute(Set<Integer> devices) {
                expectedHeadphones = devices;
            }

            @Override public void onHeadphonesLost() {
                headphonesOffline(false);
            }

            @Override public void onFinished(boolean failed) {
                if (failed) {
                    stopConversation();
                    setPhase(BubbleView.Phase.IDLE);
                    signal(RED_WAVE);
                } else if (conversation != null) {
                    conversation.speaking = false;
                    playConversation(conversation);
                } else {
                    setPhase(BubbleView.Phase.IDLE);
                }
            }
        });
        handoff = new ReadingHandoff(text -> text);
        preferences.registerOnSharedPreferenceChangeListener(settingsChanged);
        appRules.preferences().registerOnSharedPreferenceChangeListener(appRulesChanged);
        runtimePreferences = RuntimePreferences.get(this);
        runtimePreferences.registerOnSharedPreferenceChangeListener(audioSettingsChanged);
        IntentFilter noisy = new IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY);
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(audioBecomingNoisy, noisy, Context.RECEIVER_NOT_EXPORTED);
        } else {
            registerReceiver(audioBecomingNoisy, noisy);
        }
        output.audio.registerAudioDeviceCallback(audioDevices, main);
        running = true;
        ShizukuBridge.get(this).refresh();
        return restart;
    }

    private void clearTap() {
        gestureTap = null;
        main.removeCallbacks(commitTap);
    }

    private void commitTap() {
        Tap tap = gestureTap;
        if (tap == null || tap.committed || tap.awaitingUp) return;
        tap.committed = true;
        appRules.resolveTarget(target -> {
            if (gestureTap != tap || !bubble.isAttachedToWindow()) return;
            clearTap();
            if (!target.equals(tap.initialTarget) || SystemClock.uptimeMillis() - tap.lastUp > 1500) return;
            runAction(target, target.operations().action(tap.count), tap.timestamp);
        });
    }

    private void runAction(AppRules.Target target, AppRules.Action action, long timestamp) {
        if (action == AppRules.Action.NONE) return;
        if (action == AppRules.Action.STOP) {
            if (phase != BubbleView.Phase.IDLE) stopReading();
            return;
        }
        if (phase != BubbleView.Phase.IDLE) {
            boolean sameAction = conversation == null ? action == AppRules.Action.CLIPBOARD
                    : action == conversation.action && conversation.packageName.equals(target.packageName());
            stopReading();
            if (sameAction) return;
        }
        activate(target.packageName(), action, timestamp);
    }

    private void refreshAppRules() {
        appRules.refresh();
        if (conversation != null && !appRules.operations(conversation.packageName).contains(conversation.action)) {
            stopReading();
        }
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
                .setContentText("按应用规则触发朗读")
                .setContentIntent(open)
                .addAction(new Notification.Action.Builder(null, "关闭悬浮球", stop).build())
                .setOngoing(true)
                .build();
    }

    private void updateAppearance() {
        if (bubble == null) return;
        bubble.setAppearance(preferences.getInt(COLOR, DEFAULT_COLOR),
                preferences.getInt(OPACITY, DEFAULT_OPACITY) / 100f);
    }

    private void updateBubblePosition() {
        if (bubble == null) return;
        if (dragging) {
            positionUpdatePending = true;
            return;
        }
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
        positionMargin = margin;
        positionRangeX = Math.max(0, width - size - 2 * margin);
        positionRangeY = Math.max(0, height - size - 2 * margin);
        int x = margin + Math.round(positionRangeX * position(preferences, X, PRECISE_X, DEFAULT_X));
        int y = margin + Math.round(positionRangeY * position(preferences, Y, PRECISE_Y, DEFAULT_Y));
        if (layout.width == size && layout.height == size && layout.x == x && layout.y == y) return;
        layout.width = size;
        layout.height = size;
        layout.x = x;
        layout.y = y;
        if (bubble.isAttachedToWindow()) windows.updateViewLayout(bubble, layout);
    }

    private void moveBubble(MotionEvent event) {
        int x = Math.max(positionMargin, Math.min(positionMargin + positionRangeX,
                dragWindowX + Math.round(event.getRawX() - dragStartX)));
        int y = Math.max(positionMargin, Math.min(positionMargin + positionRangeY,
                dragWindowY + Math.round(event.getRawY() - dragStartY)));
        if (layout.x == x && layout.y == y) return;
        layout.x = x;
        layout.y = y;
        windows.updateViewLayout(bubble, layout);
    }

    private void finishDrag() {
        SharedPreferences.Editor editor = preferences.edit();
        if (layout.x != dragWindowX && positionRangeX > 0) {
            saveDraggedPosition(editor, X, PRECISE_X, layout.x - positionMargin, positionRangeX);
        }
        if (layout.y != dragWindowY && positionRangeY > 0) {
            saveDraggedPosition(editor, Y, PRECISE_Y, layout.y - positionMargin, positionRangeY);
        }
        editor.apply();
        dragging = false;
        bubble.setDragging(false);
        if (positionUpdatePending) {
            positionUpdatePending = false;
            updateBubblePosition();
        }
    }

    @Override public void onConfigurationChanged(Configuration configuration) {
        super.onConfigurationChanged(configuration);
        updateBubblePosition();
    }

    private void activate(String packageName, AppRules.Action action, long timestamp) {
        boolean strict = headphonesOnly();
        Set<Integer> available = output.available(strict);
        if (strict && available.isEmpty()) {
            headphonesOffline(true);
            return;
        }
        if (action == AppRules.Action.CLIPBOARD) {
            expectedHeadphones = available;
            requestRead(timestamp);
            return;
        }
        if (!ConversationSource.supports(packageName)) {
            signal(ORANGE_WAVE);
            message("暂未适配此应用的对话回复");
            return;
        }
        Conversation session;
        try {
            String key = qwenSettings.readKey();
            String host = QwenSettings.normalizeHost(qwenSettings.host());
            if (!QwenSettings.isValidKey(key)) {
                signal(RED_WAVE);
                message("请先配置 Qwen API Key");
                return;
            }
            session = new Conversation(packageName, action, host, key, qwenSettings.voice());
        } catch (GeneralSecurityException | IOException | RuntimeException error) {
            signal(RED_WAVE);
            return;
        }
        conversation = session;
        expectedHeadphones = available;
        setPhase(session.standby());
        ShizukuBridge.get(this).openConversation(session.token, packageName,
                frame -> onConversationFrame(session, frame));
    }

    private void onConversationFrame(Conversation session, ConversationFrame frame) {
        if (conversation != session || session.capture != Conversation.Capture.ACTIVE) return;
        switch (frame.status()) {
            case ConversationFrame.LEFT -> {
                pauseConversation(session);
                return;
            }
            case ConversationFrame.OK -> {
                session.missedFrames = 0;
                if (session.action == AppRules.Action.LATEST) {
                    String completed = frame.reply().completedReply().trim();
                    if (completed.isEmpty()) {
                        signal(Color.TRANSPARENT);
                        message("当前界面未找到已完成的回复");
                    }
                    session.pending.append(completed);
                    endConversationCapture(session);
                    playConversation(session);
                    return;
                }
                ConversationTracker.Update update = session.tracker.accept(frame.reply());
                if (update.replyStarted() && session.action == AppRules.Action.CONTINUOUS) {
                    session.pending.setLength(0);
                    if (session.speaking) {
                        speech.cancel();
                        session.speaking = false;
                    }
                }
                for (String segment : update.segments()) {
                    if (session.pending.length() != 0) session.pending.append('\n');
                    session.pending.append(segment);
                }
                if (update.replyEnded() && session.action == AppRules.Action.NEXT) {
                    endConversationCapture(session);
                }
                playConversation(session);
            }
            case ConversationFrame.RETRY -> {
                if (++session.missedFrames >= 12) {
                    pauseConversation(session);
                    return;
                }
            }
            default -> {
                endConversationCapture(session);
                playConversation(session);
                signal(ORANGE_WAVE);
                message(ConversationFrame.BUSY.equals(frame.status())
                        ? "对话监听被其他应用占用，请暂停该应用的 Shizuku 界面监听后重试"
                        : "无法读取对话界面，请检查 Shizuku 连接");
                return;
            }
        }
        if (conversation == session && session.capture == Conversation.Capture.ACTIVE) {
            main.postDelayed(() -> {
                if (conversation == session && session.capture == Conversation.Capture.ACTIVE) {
                    ShizukuBridge.get(this).captureConversation(session.token,
                            next -> onConversationFrame(session, next));
                }
            }, CONVERSATION_POLL_MS);
        }
    }

    private void pauseConversation(Conversation session) {
        boolean replyInProgress = session.tracker.pause();
        if (session.action == AppRules.Action.LATEST || (!replyInProgress && session.action == AppRules.Action.NEXT)) {
            endConversationCapture(session);
        } else {
            ShizukuBridge.get(this).closeConversation(session.token);
            session.capture = Conversation.Capture.PAUSED;
            session.missedFrames = 0;
            waitForConversationApp(session);
        }
        playConversation(session);
    }

    private void waitForConversationApp(Conversation session) {
        main.postDelayed(() -> {
            if (conversation != session || session.capture != Conversation.Capture.PAUSED) return;
            ShizukuBridge shizuku = ShizukuBridge.get(this);
            shizuku.focusedPackage(packageName -> {
                if (conversation != session || session.capture != Conversation.Capture.PAUSED) return;
                if (session.packageName.equals(packageName)) {
                    session.capture = Conversation.Capture.ACTIVE;
                    shizuku.openConversation(session.token, packageName,
                            frame -> onConversationFrame(session, frame));
                } else {
                    waitForConversationApp(session);
                }
            });
        }, CONVERSATION_RESUME_POLL_MS);
    }

    private void endConversationCapture(Conversation session) {
        if (session.capture == Conversation.Capture.ACTIVE) {
            ShizukuBridge.get(this).closeConversation(session.token);
        }
        session.capture = Conversation.Capture.DONE;
    }

    private void playConversation(Conversation session) {
        if (session.speaking) return;
        if (session.pending.length() == 0) {
            if (session.capture == Conversation.Capture.DONE) {
                stopConversation();
                setPhase(BubbleView.Phase.IDLE);
            } else if (phase != session.standby()) {
                setPhase(session.standby());
            }
            return;
        }

        if (!checkOutputBeforeReading()) return;
        session.speaking = true;
        String batch = session.pending.toString();
        session.pending.setLength(0);
        setPhase(BubbleView.Phase.PREPARING);
        try {
            speech.read(batch, session.host, session.key, session.voice, expectedHeadphones, headphonesOnly());
        } catch (RuntimeException error) {
            stopReading();
            signal(RED_WAVE);
        }
    }

    private void stopConversation() {
        Conversation session = conversation;
        if (session == null) return;
        conversation = null;
        endConversationCapture(session);
    }

    private void requestRead(long timestamp) {
        if (awaitingFocus || handoff == null) return;
        setPhase(BubbleView.Phase.PREPARING);
        tapTimestamp = timestamp;
        maxAgeSeconds = preferences.getInt(AGE, DEFAULT_AGE);
        awaitingFocus = true;
        layout.flags = BASE_FLAGS | WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM;
        windows.updateViewLayout(bubble, layout);
        main.postDelayed(focusTimeout, FOCUS_TIMEOUT_MS);
        if (bubble.hasWindowFocus()) readClipboard();
    }

    private void stopReading() {
        Log.d("VoiceLensSpeech", "Reading interrupted during " + phase);
        speech.cancel();
        if (awaitingFocus) releaseFocus();
        stopConversation();
        setPhase(BubbleView.Phase.IDLE);
    }

    private boolean headphonesOnly() {
        return runtimePreferences.getBoolean(RuntimePreferences.HEADPHONES_ONLY, false);
    }

    private void refreshHeadphoneMode() {
        if (!headphonesOnly() || phase == BubbleView.Phase.IDLE) return;
        if (output.available(true).isEmpty()) {
            headphonesOffline(false);
        } else {
            stopReading();
            message("防社死模式已开启，请重新触发朗读");
        }
    }

    private boolean checkOutputBeforeReading() {
        boolean strict = headphonesOnly();
        Set<Integer> available = output.available(strict);
        if ((strict && available.isEmpty()) || !available.containsAll(expectedHeadphones)) {
            headphonesOffline(false);
            return false;
        }
        expectedHeadphones = available;
        return true;
    }

    private void headphonesOffline(boolean refused) {
        clearTap();
        if (phase != BubbleView.Phase.IDLE) stopReading();
        bubble.showHeadphonesOffline(RED_WAVE);
        vibrate(85, VibrationEffect.DEFAULT_AMPLITUDE);
        message(refused ? "耳机离线 · 已拒绝朗读" : "耳机离线 · 已停止朗读和监听");
    }

    private void setPhase(BubbleView.Phase phase) {
        this.phase = phase;
        if (phase == BubbleView.Phase.IDLE) expectedHeadphones = Collections.emptySet();
        bubble.setPhase(phase);
        bubble.setContentDescription(switch (phase) {
            case IDLE -> "触发朗读";
            case PREPARING -> "正在预读";
            case PLAYING -> "正在朗读";
            case WAIT_NEXT -> "等待下一次回复";
            case LISTENING -> "持续监听回复";
            case PAUSED -> "对话监听已暂停，返回应用后恢复";
        });
    }

    private void readClipboard() {
        if (!checkOutputBeforeReading()) return;
        String playback;
        String apiKey;
        String host;
        boolean accepted = false;
        ClipboardManager clipboard = getSystemService(ClipboardManager.class);
        try {
            String text = freshClipboardText(clipboard);
            if (text == null) {
                signal(Color.TRANSPARENT);
                return;
            }

            try {
                playback = handoff.accept(text);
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
            signal(Color.TRANSPARENT);
            message("系统限制了剪贴板访问");
            return;
        } finally {
            releaseFocus();
            if (!accepted) setPhase(BubbleView.Phase.IDLE);
        }
        try {
            if (checkOutputBeforeReading()) {
                speech.read(playback, host, apiKey, qwenSettings.voice(), expectedHeadphones, headphonesOnly());
            }
        } catch (RuntimeException error) {
            setPhase(BubbleView.Phase.IDLE);
            signal(RED_WAVE);
        }
    }

    private String freshClipboardText(ClipboardManager clipboard) {
        ClipDescription description = clipboard.getPrimaryClipDescription();
        if (description == null || !isFresh(description.getTimestamp())
                || !description.hasMimeType("text/*")) return null;

        ClipData clip = clipboard.getPrimaryClip();
        if (clip == null || clip.getDescription().getTimestamp() != description.getTimestamp()) {
            return null;
        }
        StringBuilder text = new StringBuilder();
        for (int i = 0; i < clip.getItemCount(); i++) {
            CharSequence item = clip.getItemAt(i).getText();
            if (item == null || item.toString().codePoints().allMatch(
                    character -> Character.isWhitespace(character) || Character.isSpaceChar(character))) {
                continue;
            }
            if (text.length() != 0) text.append('\n');
            text.append(item);
        }
        return text.length() == 0 ? null : text.toString();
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

    private boolean isFresh(long clipboardTimestamp) {
        if (clipboardTimestamp <= 0) return false;
        long age = tapTimestamp - clipboardTimestamp;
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
        running = false;
        gestureTap = null;
        if (runtimePreferences != null) {
            runtimePreferences.unregisterOnSharedPreferenceChangeListener(audioSettingsChanged);
            output.audio.unregisterAudioDeviceCallback(audioDevices);
            unregisterReceiver(audioBecomingNoisy);
        }
        if (speech != null) speech.close();
        stopConversation();
        main.removeCallbacksAndMessages(null);
        if (preferences != null) preferences.unregisterOnSharedPreferenceChangeListener(settingsChanged);
        if (appRules != null) appRules.preferences().unregisterOnSharedPreferenceChangeListener(appRulesChanged);
        if (bubble != null) windows.removeViewImmediate(bubble);
        if (toast != null) toast.cancel();
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) {
        return null;
    }
}
