package io.nebulosa.adblazarus;

import android.Manifest;
import android.app.AppOpsManager;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.location.LocationManager;
import android.media.AudioManager;
import android.net.wifi.WifiManager;
import android.os.BatteryManager;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.Log;

/**
 * The phone for {@link Rejoin}. What adb granted is what is switched on, and nothing is by default:
 *
 * <ul><li>a scan needs the location permission, also in the background, and the phone's location on. It is
 * only asked for: its results, which would say where the phone is, are never read;
 * <li>the display needs the app-op TURN_SCREEN_ON;
 * <li>with "stay awake while charging" no display goes off by itself: that setting is off for as long as the
 * light lasts ({@link StayOn}). It takes WRITE_SECURE_SETTINGS, and {@link LitActivity} to tell a touch.</ul>
 */
@SuppressWarnings("deprecation") // no other way to ask for a scan, nor to light a display without a screen
final class WifiBack implements Rejoin.Phone {
    /** For the wifi to come back by itself, as it does from one access point to another. */
    private static final long SETTLE_MS = 10_000L;
    private static final long SPARE_MS = 2000L;
    /** A phone that takes longer to put its display off is not lit: the round would not see it go off. */
    private static final int LONGEST_MS = 10 * 60_000;
    private static final String BORROWED = "stay-on";
    /** What {@link #giveBack} waits for. */
    private static final Handler GIVING_BACK = new Handler(Looper.getMainLooper());

    private final Context c;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Rejoin rejoin = new Rejoin(this);
    private final Runnable next = this::next;
    /** The handler stands still while the phone is suspended: held during a round. */
    private final PowerManager.WakeLock awake;
    private final PowerManager.WakeLock display;

    WifiBack(Context c) {
        this.c = c;
        PowerManager power = c.getSystemService(PowerManager.class);
        awake = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "AdbLazarus:wifi");
        awake.setReferenceCounted(false);
        display = power.newWakeLock(PowerManager.SCREEN_DIM_WAKE_LOCK | PowerManager.ACQUIRE_CAUSES_WAKEUP,
                "AdbLazarus:display");
        display.setReferenceCounted(false);
    }

    /** What of it is switched on. */
    static String status(Context c) {
        boolean lights = mayTurnOn(c);
        return !mayScanAtAll(c) ? !lights ? "off" : canGoOff(c) ? "display" : "display-stays-on"
                : !lights ? "scan" : canGoOff(c) ? "scan,display" : "scan,display-stays-on";
    }

    /** A network was lost. */
    void lost() {
        if (rejoin.rests() && !status(c).equals("off")) {
            in(SETTLE_MS);
        }
    }

    /** Any other trigger, and a network that came: a round that goes on ends at once. */
    void check() {
        if (rejoin.rests() || joined()) {
            next();
        }
    }

    void stop() {
        handler.removeCallbacksAndMessages(null);
        rejoin.stop();
        awake.release();
        giveBack(c);
    }

    /**
     * For a light that nobody saw the end of: the service was ended, or the process killed. Every process calls it
     * as it starts. A display that is still on is waited for, because with the setting back it would never go off;
     * one that is on for longer than the phone lets it has somebody at it.
     */
    static void giveBack(Context c) {
        GIVING_BACK.removeCallbacksAndMessages(null);
        if (!stayOn(c).pending()) {
            LitActivity.close();
            return;
        }
        PowerManager power = c.getSystemService(PowerManager.class);
        long until = SystemClock.elapsedRealtime() + Math.min(offAfter(c), LONGEST_MS) + SPARE_MS;
        PowerManager.WakeLock awake = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "AdbLazarus:give-back");
        awake.setReferenceCounted(false);
        new Runnable() {
            @Override
            public void run() {
                if (power.isInteractive() && !LitActivity.touched() && SystemClock.elapsedRealtime() < until) {
                    awake.acquire(2 * SPARE_MS);
                    GIVING_BACK.postDelayed(this, SPARE_MS);
                } else {
                    restore(c);
                    awake.release();
                }
            }
        }.run();
    }

    private static void restore(Context c) {
        StayOn borrowed = stayOn(c);
        if (borrowed.pending() && has(c, Manifest.permission.WRITE_SECURE_SETTINGS)) {
            borrowed.restore();
            say(c, "stay awake while charging is " + setting(c) + " again");
        }
        LitActivity.close();
    }

    private static int setting(Context c) {
        return Settings.Global.getInt(c.getContentResolver(), Settings.Global.STAY_ON_WHILE_PLUGGED_IN, 0);
    }

    private static StayOn stayOn(Context c) {
        return new StayOn(new StayOn.Store() {
            @Override
            public int setting() {
                return WifiBack.setting(c);
            }

            @Override
            public void set(int value) {
                Settings.Global.putInt(c.getContentResolver(), Settings.Global.STAY_ON_WHILE_PLUGGED_IN, value);
            }

            @Override
            public int saved() {
                return Enabler.prefs(c).getInt(BORROWED, StayOn.NONE);
            }

            @Override
            public void save(int value) {
                if (!Enabler.prefs(c).edit().putInt(BORROWED, value).commit()) {
                    throw new IllegalStateException("the setting could not be written down");
                }
            }
        });
    }

    private void next() {
        long ms = rejoin.next(SystemClock.elapsedRealtime());
        if (ms > 0) {
            in(ms);
        } else {
            handler.removeCallbacks(next);
            awake.release();
        }
    }

    private void in(long ms) {
        awake.acquire(ms + SPARE_MS);
        handler.removeCallbacks(next);
        handler.postDelayed(next, ms);
    }

    @Override
    public boolean enabled() {
        return c.getSystemService(WifiManager.class).isWifiEnabled();
    }

    @Override
    public boolean joined() {
        return Enabler.onWifi(c);
    }

    @Override
    public boolean busy() {
        return isLit() || inCall();
    }

    @Override
    public boolean inCall() {
        return c.getSystemService(AudioManager.class).getMode() != AudioManager.MODE_NORMAL;
    }

    private static boolean mayScanAtAll(Context c) {
        return has(c, Manifest.permission.ACCESS_FINE_LOCATION)
                && has(c, Manifest.permission.ACCESS_BACKGROUND_LOCATION);
    }

    private static boolean has(Context c, String permission) {
        return c.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED;
    }

    @Override
    public boolean mayScan() {
        return mayScanAtAll(c) && c.getSystemService(LocationManager.class).isLocationEnabled();
    }

    @Override
    public boolean scan() {
        return c.getSystemService(WifiManager.class).startScan();
    }

    private static boolean mayTurnOn(Context c) {
        return c.getSystemService(AppOpsManager.class).unsafeCheckOpNoThrow("android:turn_screen_on",
                c.getApplicationInfo().uid, c.getPackageName()) == AppOpsManager.MODE_ALLOWED;
    }

    private static boolean staysOn(Context c) {
        Intent battery = c.registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        int plugged = battery == null ? 0 : battery.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0);
        return (setting(c) & plugged) != 0;
    }

    private static int offAfter(Context c) {
        return Settings.System.getInt(c.getContentResolver(), Settings.System.SCREEN_OFF_TIMEOUT, LONGEST_MS);
    }

    private static boolean canGoOff(Context c) {
        return offAfter(c) <= LONGEST_MS && (!staysOn(c)
                || Settings.canDrawOverlays(c) && has(c, Manifest.permission.WRITE_SECURE_SETTINGS));
    }

    @Override
    public boolean mayLight() {
        return mayTurnOn(c) && canGoOff(c);
    }

    @Override
    public void light() {
        say("lighting the display");
        GIVING_BACK.removeCallbacksAndMessages(null);
        if (has(c, Manifest.permission.WRITE_SECURE_SETTINGS)) {
            stayOn(c).hold();
        }
        if (Settings.canDrawOverlays(c)) {
            LitActivity.open(c);
        }
        display.acquire(Rejoin.LIT_MS + SPARE_MS);
    }

    @Override
    public boolean isLit() {
        return c.getSystemService(PowerManager.class).isInteractive();
    }

    @Override
    public boolean touched() {
        return LitActivity.touched();
    }

    @Override
    public void letGo() {
        display.release(); // the black screen stays until it is off, to tell a touch
    }

    @Override
    public void end() {
        restore(c);
    }

    @Override
    public void say(String what) {
        say(c, what);
    }

    private static void say(Context c, String what) {
        String line = Enabler.stamp() + " wifi: " + what;
        Log.i(Enabler.TAG, line);
        Enabler.remember(c, line);
    }
}
