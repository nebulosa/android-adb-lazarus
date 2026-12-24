package io.nebulosa.adblazarus;

import android.content.Context;
import android.content.SharedPreferences;
import android.database.ContentObserver;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.Log;

import io.nebulosa.adblazarus.tunnel.AdbPorts;
import io.nebulosa.adblazarus.tunnel.AdbdHealth;
import io.nebulosa.adblazarus.tunnel.Diary;
import io.nebulosa.adblazarus.tunnel.PortFinder;
import io.nebulosa.adblazarus.tunnel.Recovery;
import io.nebulosa.adblazarus.tunnel.Tunnel;
import io.nebulosa.adblazarus.tunnel.TunnelSettings;

import java.security.GeneralSecurityException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * The tunnel as this phone runs it: off until someone switches it on, kept up by {@link
 * KeepService} from then on. It needs no permission from adb, so it can carry the first pairing.
 * Used from the main thread only; the tunnel's own threads report through {@link #tunnelChanged}.
 *
 * <p>{@link #check} is the whole self-check, and every trigger ends in it. It believes no flag: the
 * relay has to answer now, and adbd has to take a connection on the port it announced.
 */
final class RemoteAccess {
    /** The longest one attempt to reach the relay, or one proof that it answers, keeps the phone awake. */
    private static final long WORK_MS = 45_000L;
    /** The phone stays awake this long after the last byte of an adb connection, not for as long as it is open. */
    private static final long TRAFFIC_MS = 60_000L;
    private static final String AWAKE_LEFT = "awake-left";
    private static final String PAIRING_EXPIRY = "adb_allowed_connection_time";

    private static RemoteAccess only;

    private final Context context;
    private final SharedPreferences prefs;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final AdbPorts ports = new AdbPorts();
    private final Diary diary = new Diary();
    private final PortFinder finder;
    /** One search at a time, away from the main thread. */
    private final ExecutorService searching = Executors.newSingleThreadExecutor();
    private final AdbdHealth adbd = new AdbdHealth();
    private final AdbDiscovery discovery;
    private final PowerManager.WakeLock working;
    private final PowerManager.WakeLock traffic;
    private final PowerManager.WakeLock recovering;
    private final Recovery recovery;

    private volatile Tunnel tunnel; // written on the main thread alone
    private Network network;
    private boolean validated;
    private Runnable watcher = () -> {};
    private volatile String problem = "";
    private String logged = "";
    private boolean looking;
    private final Runnable lastTry = () -> {
        if (tunnel != null) {
            tunnel.check();
        }
    };

    private final ConnectivityManager.NetworkCallback networks = new ConnectivityManager.NetworkCallback() {
        @Override
        public void onAvailable(Network now) {
            boolean moved = !now.equals(network);
            network = now;
            validated = false;
            recover();
            if (tunnel != null && moved) {
                working.acquire(WORK_MS);
                tunnel.networkChanged();
                discovery.restart();
            }
        }

        /** The network was there but led nowhere, a captive portal say, and now it does. */
        @Override
        public void onCapabilitiesChanged(Network now, NetworkCapabilities caps) {
            boolean leads = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED);
            if (tunnel != null && leads && !validated) {
                working.acquire(WORK_MS);
                tunnel.check();
            }
            validated = leads;
        }

        @Override
        public void onLost(Network gone) {
            if (gone.equals(network)) {
                network = null;
                recover();
            }
        }
    };

    /** Wireless debugging was switched: its port is another one now, or none. */
    private final ContentObserver debuggingSwitch = new ContentObserver(main) {
        @Override
        public void onChange(boolean self) {
            if (tunnel != null) {
                diary.add("wireless debugging was switched "
                        + (Enabler.isOn(context, Enabler.WIRELESS) ? "on" : "off"));
                discovery.restart();
                look();
            }
        }
    };

    private RemoteAccess(Context c) {
        context = c;
        prefs = Enabler.prefs(c, "tunnel");
        finder = new PortFinder(ports, AdbDiscovery::own, diary, () -> Enabler.isOn(c, Enabler.WIRELESS));
        discovery = new AdbDiscovery(c, ports, diary, () -> watcher.run());
        working = lock("AdbLazarus:working");
        traffic = lock("AdbLazarus:adb-traffic");
        recovering = lock("AdbLazarus:recovering");
        recovery = new Recovery(new Recovery.Lock() {
            @Override
            public void hold(long ms) {
                recovering.acquire(ms);
                main.postDelayed(lastTry, Math.max(0, ms - Recovery.LAST_TRY_MS));
            }

            @Override
            public void release() {
                main.removeCallbacks(lastTry);
                if (recovering.isHeld()) { // Android has let it go by itself when its time was up
                    recovering.release();
                }
            }
        }, prefs.getLong(AWAKE_LEFT, Recovery.MOST_MS));
    }

    private PowerManager.WakeLock lock(String name) {
        PowerManager.WakeLock l = context.getSystemService(PowerManager.class)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, name);
        l.setReferenceCounted(false);
        return l;
    }

    static synchronized RemoteAccess of(Context c) {
        if (only == null) {
            only = new RemoteAccess(c.getApplicationContext());
        }
        return only;
    }

    boolean isOn() {
        return prefs.getBoolean("on", false);
    }

    /** The relay in use, or null when none has been given yet. */
    TunnelSettings settings() {
        String link = prefs.getString("link", null);
        return link == null ? null : TunnelSettings.parse(link);
    }

    /** Keeps new settings. The tunnel is left off: switching it on is always a separate act. */
    void use(TunnelSettings s) {
        set(false);
        prefs.edit().putString("link", s.toLink()).commit();
    }

    /** The switch. Off cuts everything before it returns, and outlives a restart of the app. */
    void set(boolean on) {
        prefs.edit().putBoolean("on", on).commit();
        if (on) {
            ensure();
        } else {
            stop();
        }
        Enabler.remember(context, Enabler.stamp() + " remote access: " + (on ? "on" : "off"));
    }

    /** What adb's shell may ask of {@link ShellReceiver}, besides what every build answers. */
    String command(String what, String arg) {
        switch (what) {
            case "key":
                try {
                    return PhoneKey.get().publicLine("adb-lazarus");
                } catch (GeneralSecurityException e) {
                    throw new IllegalArgumentException("this phone's key cannot be used: " + e.getMessage(), e);
                }
            case "diagnose":
                return Status.text(context) + "\n" + diary.text();
            case "use":
                use(TunnelSettings.parse(arg));
                return "kept, and off";
            case "on":
                if (settings() == null) {
                    throw new IllegalArgumentException("no relay yet: use LINK first");
                }
                set(true);
                Enabler.ensureService(context, "shell");
                return "on";
            case "off":
                set(false);
                return "off";
            default:
                throw new IllegalArgumentException("it knows status, check, diagnose, key, use, on and off, not " + what);
        }
    }

    /** Brings the tunnel up when it should be and is not. */
    private void ensure() {
        if (!isOn() || tunnel != null || settings() == null) {
            return;
        }
        try {
            tunnel = new Tunnel(settings(), PhoneKey.get(), finder, diary, () -> Status.text(context),
                    () -> main.post(this::tunnelChanged));
        } catch (GeneralSecurityException e) {
            problem = "this phone's key cannot be used: " + e.getMessage();
            Log.w(Enabler.TAG, problem, e);
            watcher.run();
            return;
        }
        problem = "";
        working.acquire(WORK_MS);
        discovery.restart();
        context.getContentResolver().registerContentObserver(
                Settings.Global.getUriFor(Enabler.WIRELESS), false, debuggingSwitch);
        network = context.getSystemService(ConnectivityManager.class).getActiveNetwork();
        tunnel.start();
        context.getSystemService(ConnectivityManager.class).registerDefaultNetworkCallback(networks, main);
    }

    /** Every trigger ends here: the tunnel is up or being tried, the relay answers, adbd answers. */
    void check() {
        ensure();
        if (tunnel == null) {
            return;
        }
        keepPairing();
        recover();
        working.acquire(WORK_MS);
        tunnel.check();
        look();
    }

    /** Keeps the phone awake for the first retries, as far as {@link Recovery} allows. */
    private void recover() {
        recovery.look(tunnel == null ? Tunnel.State.OFF : tunnel.state(), network != null, SystemClock.elapsedRealtime());
        keepLeft();
    }

    /** What is left outlives the process: one that Android ends again and again gets no more of it. */
    private void keepLeft() {
        if (prefs.getLong(AWAKE_LEFT, Recovery.MOST_MS) != recovery.left()) {
            prefs.edit().putLong(AWAKE_LEFT, recovery.left()).apply();
        }
    }

    /** The service is gone, and with it what minds the locks: none outlives it. */
    void rest() {
        recovery.rest(SystemClock.elapsedRealtime());
        keepLeft();
        for (PowerManager.WakeLock l : new PowerManager.WakeLock[] {working, traffic}) {
            if (l.isHeld()) {
                l.release();
            }
        }
    }

    /** Asks whether adbd still answers where it did, and searches the phone for it when it does not. */
    private void look() {
        if (!Enabler.onWifi(context) || !Enabler.isOn(context, Enabler.WIRELESS)) {
            adbd.off();
            return;
        }
        if (looking) {
            return;
        }
        looking = true;
        searching.execute(() -> {
            boolean there = finder.look();
            main.post(() -> {
                looking = false;
                adbdAnswered(there);
                watcher.run();
            });
        });
    }

    /**
     * Android's switch may say on while no adbd listens. When several checks in a row searched the
     * whole phone and found none, wireless debugging is switched off, and {@link Enabler}
     * switches it on again.
     */
    private void adbdAnswered(boolean yes) {
        if (yes) {
            adbd.answered();
            return;
        }
        if (tunnel == null) {
            return;
        }
        discovery.restart();
        if (adbd.silent(SystemClock.elapsedRealtime())) {
            Enabler.remember(context, Enabler.stamp() + " wireless debugging is on but no adbd answers: switched off and on");
            write(Enabler.WIRELESS, 0);
        }
    }

    /**
     * Android forgets a paired computer that has not connected for 7 days, and pairing again needs
     * someone at the phone. 0 is its own «never», the switch «Disable adb authorization timeout».
     */
    private void keepPairing() {
        if (Settings.Global.getLong(context.getContentResolver(), PAIRING_EXPIRY, -1) != 0) {
            write(PAIRING_EXPIRY, 0);
        }
    }

    private void write(String setting, int value) {
        try {
            Settings.Global.putInt(context.getContentResolver(), setting, value);
        } catch (SecurityException e) {
            Log.w(Enabler.TAG, setting + " could not be written: grant WRITE_SECURE_SETTINGS from adb", e);
        }
    }

    private void stop() {
        if (tunnel == null) {
            return;
        }
        Tunnel was = tunnel;
        tunnel = null;
        was.stop();
        context.getSystemService(ConnectivityManager.class).unregisterNetworkCallback(networks);
        context.getContentResolver().unregisterContentObserver(debuggingSwitch);
        network = null;
        discovery.stop();
        tunnelChanged();
    }

    private void tunnelChanged() {
        if (tunnel != null && tunnel.takeTraffic()) {
            traffic.acquire(TRAFFIC_MS);
        }
        recover(); // before the lock below is let go, or the phone could be suspended between the two
        // An attempt or a proof under way is finished awake; after the first retries the phone may sleep
        // between attempts, and the next alarm wakes it for one more.
        if (tunnel != null && tunnel.working()) {
            if (!working.isHeld()) {
                working.acquire(WORK_MS);
            }
        } else if (working.isHeld()) {
            working.release();
        }
        String now = "remote access: " + state() + (lastError().isEmpty() ? "" : " (last error: " + lastError() + ")");
        if (!now.equals(logged)) {
            logged = now;
            Log.i(Enabler.TAG, now);
            watcher.run();
        }
    }

    /** One runnable is told of every change: the service, for its notification. */
    void watch(Runnable r) {
        watcher = r;
    }

    String state() {
        if (settings() == null) {
            return "not set up";
        }
        if (tunnel == null) {
            return "off";
        }
        switch (tunnel.state()) {
            case CONNECTED:
                return tunnel.connections() > 0 ? "a computer is connected" : "on, waiting for a computer";
            case CONNECTING:
                return "connecting to the relay";
            case WAITING:
                return "no relay, trying again soon";
            default:
                return "off";
        }
    }

    /** What {@link Status} adds about the tunnel. It is also read from the tunnel's own threads. */
    String status() {
        Tunnel t = tunnel;
        return " build=full tunnel=" + (t == null ? "off" : t.state().name().toLowerCase(java.util.Locale.ROOT))
                + " adb-port=" + adbPort()
                + " last-error=" + (lastError().isEmpty() ? "none" : lastError().replace(' ', '_'));
    }

    String lastError() {
        Tunnel t = tunnel;
        return t == null || t.lastError().isEmpty() ? problem : t.lastError();
    }

    int adbPort() {
        return finder.known();
    }

    /** What was tried to find adbd's ports, for the screen. */
    String diary() {
        return diary.text();
    }

    boolean pairingCodeOnScreen() {
        return ports.port(AdbPorts.Kind.PAIRING) > 0;
    }

    /** Only the full build's screen: {@link RemoteScreen}, under the name both builds share. */
    static final class Screen extends RemoteScreen {
        Screen(MainActivity activity, android.widget.LinearLayout page) {
            super(activity, page);
        }
    }
}
