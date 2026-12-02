package com.voicelens;

import android.app.KeyguardManager;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.pm.PackageManager;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.RemoteException;
import android.os.SystemClock;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

import rikka.shizuku.Shizuku;

final class ShizukuBridge {
    enum State { STOPPED, UPDATE_REQUIRED, NEED_PERMISSION, CONNECTING, READY }

    private static final String MANAGER = "moe.shizuku.privileged.api";
    private static final int PERMISSION_REQUEST = 87;
    private static ShizukuBridge instance;

    static ShizukuBridge get(Context context) {
        if (instance == null) instance = new ShizukuBridge(context.getApplicationContext());
        return instance;
    }

    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final List<Runnable> listeners = new ArrayList<>();
    private final Shizuku.UserServiceArgs args;
    private final KeyguardManager keyguard;
    private final PowerManager power;
    private final ServiceConnection connection = new ServiceConnection() {
        @Override public void onServiceConnected(ComponentName name, IBinder binder) {
            main.post(() -> {
                main.removeCallbacks(bindingExpired);
                service = IVoiceLensShell.Stub.asInterface(binder);
                binding = false;
                changed();
            });
        }

        @Override public void onServiceDisconnected(ComponentName name) {
            main.post(ShizukuBridge.this::disconnected);
        }
    };
    private IVoiceLensShell service;
    private boolean binding;
    private final Runnable bindingExpired = () -> {
        binding = false;
        changed();
    };

    private ShizukuBridge(Context context) {
        keyguard = context.getSystemService(KeyguardManager.class);
        power = context.getSystemService(PowerManager.class);
        args = new Shizuku.UserServiceArgs(new ComponentName(context, VoiceLensShell.class))
                .processNameSuffix("window_shell")
                .daemon(false)
                .version(BuildConfig.VERSION_CODE);
        Shizuku.addBinderDeadListener(this::disconnected);
        Shizuku.addRequestPermissionResultListener((request, result) -> {
            if (request == PERMISSION_REQUEST) refresh();
        });
        Shizuku.addBinderReceivedListenerSticky(this::refresh);
    }

    void addListener(Runnable listener) {
        listeners.add(listener);
    }

    void removeListener(Runnable listener) {
        listeners.remove(listener);
    }

    State state() {
        try {
            if (!Shizuku.pingBinder()) return State.STOPPED;
            if (Shizuku.isPreV11() || Shizuku.getVersion() < 13) return State.UPDATE_REQUIRED;
            if (Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) return State.NEED_PERMISSION;
            if (service != null && service.asBinder().isBinderAlive()) return State.READY;
            return State.CONNECTING;
        } catch (RuntimeException disconnected) {
            return State.STOPPED;
        }
    }

    void refresh() {
        ensureBound();
        changed();
    }

    void connect(Context screen) {
        State status = state();
        if (status == State.NEED_PERMISSION) {
            try {
                if (!Shizuku.shouldShowRequestPermissionRationale()) {
                    Shizuku.requestPermission(PERMISSION_REQUEST);
                    return;
                }
            } catch (RuntimeException disconnected) {
                refresh();
                return;
            }
        }
        if (status == State.CONNECTING) {
            refresh();
            return;
        }
        Intent open = screen.getPackageManager().getLaunchIntentForPackage(MANAGER);
        if (open != null) {
            screen.startActivity(open);
        } else {
            Toast.makeText(screen, "请先安装并启动 Shizuku", Toast.LENGTH_SHORT).show();
        }
    }

    void isChatGptFocused(Consumer<Boolean> callback) {
        checkChatGptFocus(focused -> callback.accept(Boolean.TRUE.equals(focused)));
    }

    // A null result means focus could not be checked.
    void checkChatGptFocus(Consumer<Boolean> callback) {
        if (!power.isInteractive() || keyguard.isKeyguardLocked()) {
            callback.accept(null);
            return;
        }
        long queuedAt = SystemClock.elapsedRealtime();
        call(remote -> SystemClock.elapsedRealtime() - queuedAt <= 750 ? remote.isChatGptFocused() : null,
                focused -> callback.accept(power.isInteractive() && !keyguard.isKeyguardLocked() ? focused : null));
    }

    void setBatteryExemption(boolean enabled, Consumer<Boolean> callback) {
        call(remote -> remote.setBatteryExemption(enabled), result -> callback.accept(Boolean.TRUE.equals(result)));
    }

    void openConversation(long token, Consumer<ConversationFrame> callback) {
        conversationCall(remote -> remote.openConversation(token), callback);
    }

    void captureConversation(long token, Consumer<ConversationFrame> callback) {
        conversationCall(remote -> remote.captureConversation(token), callback);
    }

    void closeConversation(long token) {
        IVoiceLensShell remote = service;
        if (remote == null) return;
        worker.execute(() -> {
            try {
                remote.closeConversation(token);
            } catch (RemoteException | RuntimeException ignored) {
                // A dead shell process releases the automation connection itself.
            }
        });
    }

    private void conversationCall(Operation<String> operation, Consumer<ConversationFrame> callback) {
        if (!power.isInteractive() || keyguard.isKeyguardLocked()) {
            callback.accept(ConversationFrame.decode(ConversationFrame.LEFT));
            return;
        }
        call(operation, encoded -> callback.accept(ConversationFrame.decode(
                !power.isInteractive() || keyguard.isKeyguardLocked() ? ConversationFrame.LEFT : encoded)));
    }

    private void ensureBound() {
        if (state() != State.CONNECTING || binding) return;
        binding = true;
        try {
            Shizuku.bindUserService(args, connection);
            main.removeCallbacks(bindingExpired);
            main.postDelayed(bindingExpired, 4000);
        } catch (RuntimeException disconnected) {
            binding = false;
        }
    }

    private void disconnected() {
        service = null;
        binding = false;
        main.removeCallbacks(bindingExpired);
        changed();
    }

    private void changed() {
        for (Runnable listener : new ArrayList<>(listeners)) listener.run();
    }

    private interface Operation<T> {
        T run(IVoiceLensShell remote) throws RemoteException;
    }

    private <T> void call(Operation<T> operation, Consumer<T> callback) {
        if (state() != State.READY) {
            ensureBound();
            callback.accept(null);
            return;
        }
        IVoiceLensShell remote = service;
        worker.execute(() -> {
            T result = null;
            try {
                result = operation.run(remote);
            } catch (RemoteException | RuntimeException ignored) {
                // A dead or revoked connection cannot provide a trusted focus result.
            }
            T value = result;
            main.post(() -> callback.accept(service == remote && state() == State.READY ? value : null));
        });
    }
}
