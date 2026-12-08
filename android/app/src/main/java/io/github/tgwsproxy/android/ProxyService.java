package io.github.tgwsproxy.android;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.util.Log;

import com.chaquo.python.PyObject;
import com.chaquo.python.Python;
import com.chaquo.python.android.AndroidPlatform;

import java.security.SecureRandom;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class ProxyService extends Service {
    static final int PORT = 1443;
    static final String ADDRESS = "127.0.0.1";
    private static final String ACTION_STOP = "io.github.tgwsproxy.android.STOP";
    private static final String CHANNEL = "proxy";
    private static final int NOTIFICATION_ID = 1;
    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor(
            task -> new Thread(task, "tg-ws-proxy"));

    enum State {
        STOPPED(R.string.state_stopped),
        STARTING(R.string.state_starting),
        RUNNING(R.string.state_running),
        STOPPING(R.string.state_stopping),
        FAILED(R.string.state_failed);

        final int label;

        State(int label) {
            this.label = label;
        }
    }

    // The activity, service, and state listeners all access this state on the main thread.
    private static final Set<Runnable> stateListeners = new LinkedHashSet<>();
    private static State state = State.STOPPED;
    private final Handler main = new Handler(Looper.getMainLooper());
    private Session session;

    static State state() {
        return state;
    }

    static void addStateListener(Runnable listener) {
        stateListeners.add(listener);
    }

    static void removeStateListener(Runnable listener) {
        stateListeners.remove(listener);
    }

    static Intent stopIntent(Context context) {
        return new Intent(context, ProxyService.class).setAction(ACTION_STOP);
    }

    static String secret(Context context) {
        var preferences = context.getSharedPreferences("proxy", MODE_PRIVATE);
        String secret = preferences.getString("secret", null);
        if (secret == null) {
            byte[] random = new byte[16];
            new SecureRandom().nextBytes(random);
            StringBuilder hex = new StringBuilder(32);
            for (byte value : random) {
                hex.append(Character.forDigit((value & 0xFF) >>> 4, 16));
                hex.append(Character.forDigit(value & 0xF, 16));
            }
            secret = hex.toString();
            preferences.edit().putString("secret", secret).apply();
        }
        return secret;
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            if (session == null) {
                stopSelf();
            } else if (state != State.STOPPING) {
                setState(State.STOPPING);
                session.requestStop();
            }
            return START_NOT_STICKY;
        }
        if (session != null) {
            return START_NOT_STICKY;
        }

        NotificationManager notifications = getSystemService(NotificationManager.class);
        notifications.createNotificationChannel(new NotificationChannel(
                CHANNEL, getString(R.string.notification_channel), NotificationManager.IMPORTANCE_LOW));
        startForeground(NOTIFICATION_ID, notification(State.STARTING));
        setState(State.STARTING);
        session = new Session(secret(this));
        WORKER.execute(session::run);
        return START_NOT_STICKY;
    }

    @Override
    public void onDestroy() {
        if (session != null) {
            session.requestStop();
            session = null;
            setState(State.STOPPED);
        }
        super.onDestroy();
    }

    private void setState(State next) {
        state = next;
        stateListeners.forEach(Runnable::run);
        if (next == State.RUNNING || next == State.STOPPING) {
            getSystemService(NotificationManager.class).notify(NOTIFICATION_ID, notification(next));
        }
    }

    private Notification notification(State shown) {
        int flags = PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT;
        PendingIntent open = PendingIntent.getActivity(this, 0,
                new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), flags);
        PendingIntent stop = PendingIntent.getService(this, 1, stopIntent(this), flags);
        Notification.Builder builder = new Notification.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(getString(R.string.app_name))
                .setContentText(getString(shown.label))
                .setContentIntent(open)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .addAction(new Notification.Action.Builder(null, getString(R.string.stop), stop).build());
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            builder.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE);
        }
        return builder.build();
    }

    public final class Session {
        private final String secret;
        private volatile boolean stopping;
        private volatile PyObject runner;

        private Session(String secret) {
            this.secret = secret;
        }

        public boolean isStopping() {
            return stopping;
        }

        public void onListening() {
            main.post(() -> {
                if (session == this && !stopping) {
                    setState(State.RUNNING);
                }
            });
        }

        private void run() {
            try {
                if (stopping) {
                    return;
                }
                if (!Python.isStarted()) {
                    Python.start(new AndroidPlatform(getApplicationContext()));
                }
                runner = Python.getInstance().getModule("android_proxy").callAttr("Runner");
                if (!stopping) {
                    runner.callAttr("run", PORT, secret, this);
                }
            } catch (RuntimeException error) {
                Log.e("TGWSProxy", "Proxy worker failed", error);
            } finally {
                runner = null;
                main.post(() -> {
                    if (session == this) {
                        session = null;
                        stopForeground(STOP_FOREGROUND_REMOVE);
                        setState(stopping ? State.STOPPED : State.FAILED);
                        stopSelf();
                    }
                });
            }
        }

        private void requestStop() {
            stopping = true;
            PyObject current = runner;
            if (current != null) {
                new Thread(() -> current.callAttr("stop"), "tg-ws-proxy-stop").start();
            }
        }
    }
}
