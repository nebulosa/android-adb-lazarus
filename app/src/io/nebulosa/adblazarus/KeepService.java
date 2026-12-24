package io.nebulosa.adblazarus;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.database.ContentObserver;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.Settings;

/**
 * The quick trigger: it stays up, is told by the system when a wifi network connects and when one
 * of the two switches moves, and checks every two minutes besides. It also carries the tunnel of
 * {@link RemoteAccess}, in the build that has one.
 */
public final class KeepService extends Service {
    private static final String CHANNEL = "keep";
    /** Remote access shows in the status bar while it is on; the rest stays out of the way. */
    private static final String REMOTE_CHANNEL = "remote";
    private static final long TICK_MS = 2 * 60 * 1000L;
    private static final long SETTLE_MS = 3_000L;
    private static final long WIFI_SETTLE_MS = 4_000L;
    private static final long WIFI_SLOW_MS = 20_000L;
    /** For the check itself, after the wait before it. */
    private static final long CHECK_MS = 2_000L;

    /** The one that runs, or null. */
    private static KeepService alive;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private Soon soon;
    private ConnectivityManager.NetworkCallback callback;
    private RemoteAccess remote;
    private WifiBack wifi;
    /**
     * The waits below stand still while the phone is suspended, and would end with the next alarm. One lock for
     * each, because a lock asked for again forgets the longer time it had.
     */
    private PowerManager.WakeLock switchSettles;
    private PowerManager.WakeLock wifiSettles;
    /** Android switched one off: written back once it has settled, not at the next tick. */
    private final ContentObserver switches = new ContentObserver(handler) {
        @Override
        public void onChange(boolean self) {
            if (!Enabler.isOn(KeepService.this, Enabler.USB) || !Enabler.isOn(KeepService.this, Enabler.WIRELESS)) {
                switchSettles.acquire(SETTLE_MS + CHECK_MS);
                handler.removeCallbacks(settled);
                handler.postDelayed(settled, SETTLE_MS);
            }
        }
    };
    private final Runnable settled = () -> Enabler.run(this, "switched-off");
    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            Enabler.run(KeepService.this, "tick");
            remote.check();
            wifi.check();
            handler.postDelayed(this, TICK_MS);
        }
    };

    private final Runnable beat = this::beat;

    /** Whether it runs, which then puts {@link Soon}'s alarm off. */
    static boolean lives() {
        if (alive == null) {
            return false;
        }
        alive.beat();
        return true;
    }

    private void beat() {
        handler.removeCallbacks(beat);
        long next = soon.beat(Enabler.wantsSoon(this));
        if (next != 0) {
            handler.postDelayed(beat, next);
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        if (Enabler.resting(this)) { // Android brought it back by itself: it goes in onStartCommand
            return;
        }
        switchSettles = lock("AdbLazarus:switch-settles");
        wifiSettles = lock("AdbLazarus:wifi-settles");
        wifi = new WifiBack(this);
        remote = RemoteAccess.of(this);
        remote.watch(() -> getSystemService(NotificationManager.class).notify(1, notification()));
        getSystemService(NotificationManager.class).createNotificationChannel(
                new NotificationChannel(CHANNEL, "ADB Lazarus", NotificationManager.IMPORTANCE_MIN));
        getSystemService(NotificationManager.class).createNotificationChannel(new NotificationChannel(
                REMOTE_CHANNEL, "Remote access", NotificationManager.IMPORTANCE_LOW));
        callback = new ConnectivityManager.NetworkCallback() {
            @Override
            public void onAvailable(Network network) {
                // Android switches wireless debugging off while the network changes; ask for it
                // again once the new network has settled, twice to cover a slow hand-over.
                wifiSettles.acquire(WIFI_SLOW_MS + CHECK_MS);
                handler.postDelayed(() -> Enabler.run(KeepService.this, "wifi-up"), WIFI_SETTLE_MS);
                handler.postDelayed(() -> Enabler.run(KeepService.this, "wifi-up"), WIFI_SLOW_MS);
                handler.post(wifi::check);
            }

            @Override
            public void onLost(Network network) {
                handler.post(wifi::lost);
            }
        };
        getSystemService(ConnectivityManager.class).registerNetworkCallback(
                new NetworkRequest.Builder()
                        .addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build(),
                callback);
        for (String s : new String[] {Enabler.USB, Enabler.WIRELESS}) {
            getContentResolver().registerContentObserver(Settings.Global.getUriFor(s), false, switches);
        }
        handler.postDelayed(tick, TICK_MS);
        soon = new Soon(Enabler.soon(this));
        alive = this;
    }

    private PowerManager.WakeLock lock(String name) {
        PowerManager.WakeLock l = getSystemService(PowerManager.class).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, name);
        l.setReferenceCounted(false);
        return l;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (remote == null) {
            stopSelf();
            return START_NOT_STICKY;
        }
        try {
            startForeground(1, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        } catch (IllegalStateException e) {
            // Android restarted it by itself at a moment it does not allow one to stay: the alarm,
            // which is allowed to, starts it again.
            Enabler.remember(this, Enabler.stamp() + " service NOT kept: " + e);
            Enabler.armAlarm(this);
            stopSelf();
            return START_NOT_STICKY;
        }
        beat();
        remote.check();
        wifi.check();
        if (intent == null) { // the triggers have run it already
            Enabler.run(this, "service(restart)");
        }
        return Enabler.refusesServices(this) ? START_NOT_STICKY : START_STICKY;
    }

    private Notification notification() {
        Notification.Builder n = new Notification.Builder(this, remote.isOn() ? REMOTE_CHANNEL : CHANNEL)
                .setSmallIcon(android.R.drawable.stat_notify_sync_noanim)
                .setContentTitle("ADB Lazarus")
                .setContentText(remote.isOn() ? "Remote access: " + remote.state()
                        : "Keeps USB and wireless debugging on")
                .setContentIntent(PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class),
                        PendingIntent.FLAG_IMMUTABLE))
                .setOnlyAlertOnce(true)
                .setOngoing(true);
        if (remote.isOn()) {
            // It opens the screen, which asks first: from far away it cannot be undone.
            n.addAction(new Notification.Action.Builder(null, "Turn off remote access",
                    PendingIntent.getActivity(this, 1, new Intent(this, MainActivity.class)
                            .setAction(MainActivity.TURN_OFF), PendingIntent.FLAG_IMMUTABLE)).build());
        }
        return n.build();
    }

    @Override
    public void onDestroy() {
        if (remote == null) {
            super.onDestroy();
            return;
        }
        remote.watch(() -> {});
        remote.rest();
        handler.removeCallbacksAndMessages(null);
        alive = null;
        soon.end();
        wifi.stop();
        for (PowerManager.WakeLock l : new PowerManager.WakeLock[] {switchSettles, wifiSettles}) {
            if (l.isHeld()) {
                l.release();
            }
        }
        getContentResolver().unregisterContentObserver(switches);
        getSystemService(ConnectivityManager.class).unregisterNetworkCallback(callback);
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
