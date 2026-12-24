package io.nebulosa.adblazarus;

import android.app.ActivityManager;
import android.app.ActivityOptions;
import android.app.AlarmManager;
import android.app.PendingIntent;
import android.app.job.JobInfo;
import android.app.job.JobScheduler;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.Log;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * Keeps the phone reachable by adb over wifi. Android switches wireless debugging off at every
 * reboot and at every wifi network change, and stops adbd altogether when USB debugging is off
 * too; this writes both switches back on.
 *
 * Independent triggers call {@link #wake}, because vendors hold each of them back in their own
 * way: the boot receiver, a foreground service (told of a wifi network and of a switch that moved,
 * plus a 2 minute tick), an exact alarm every 5 minutes and two persisted jobs (MagicOS releases
 * jobs in batches about every 25 minutes: a safety net, not a quick reaction). Any of them sets all
 * the others up again.
 *
 * Everything here works before the first unlock after a boot: what is kept is in the storage that
 * Android opens at boot, and holds no secret.
 */
final class Enabler {
    static final String TAG = "AdbLazarus";
    static final String PREFS = "log";
    static final int JOB_PERIODIC = 1;
    static final int JOB_ON_WIFI = 2;
    static final long WIFI_RECHECK_MS = 3 * 60 * 1000L;
    static final long ALARM_MS = 5 * 60 * 1000L;
    static final long LAST_RESORT_MS = 12 * 60 * 1000L;
    private static final long REST_MS = ALARM_MS - 30_000L;
    private static final long CRASH_ROW_MS = 2 * ALARM_MS;
    static final String SOON = "soon";
    static final String USB = "adb_enabled";
    static final String WIRELESS = "adb_wifi_enabled";

    private static final long LIFT_AGAIN_MS = 10 * 60 * 1000L;
    private static long liftedAt;
    private static final Asks USB_ASKS = new Asks();
    private static final Asks WIRELESS_ASKS = new Asks();

    private Enabler() {}

    /**
     * What every trigger does. The alarm comes first: whatever fails after it, there is a next time.
     */
    static void wake(Context c, String why) {
        armAlarm(c);
        schedule(c);
        run(c, why);
        ensureService(c, why);
        liftRestriction(c);
    }

    /**
     * Some vendors' managers put an app whose process ended among those that Android keeps from
     * running in the background, which outlives a reboot, and take it out when one of its screens
     * opens. So when Android says this app is there, {@link WakeActivity} is opened.
     */
    private static void liftRestriction(Context c) {
        long now = SystemClock.elapsedRealtime();
        if (!restricted(c) || !Settings.canDrawOverlays(c) || liftedAt != 0 && now - liftedAt < LIFT_AGAIN_MS) {
            return;
        }
        liftedAt = now;
        remember(c, stamp() + " kept from running in the background: opening a screen to be let out");
        c.startActivity(new Intent(c, WakeActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NO_ANIMATION));
    }

    /**
     * MediaTek's manager refuses to start a service, which a job is too, of an app whose process ended,
     * and marks the app as stopped each time: Android then gives it no boot. Where that manager is,
     * nothing here asks for a service while the process is gone; the alarms do the work, {@link Soon}
     * the first of them.
     */
    static boolean refusesServices(Context c) {
        try {
            return c.getPackageManager().getApplicationInfo("com.mediatek.duraspeed", 0).enabled;
        } catch (PackageManager.NameNotFoundException e) {
            return false; // the answer: this phone has no such manager
        }
    }

    static boolean restricted(Context c) {
        return c.getSystemService(ActivityManager.class).isBackgroundRestricted();
    }

    /** Writes the two switches when needed and says in the log what it found and did. */
    static void run(Context c, String why) {
        Network wifi = wifi(c);
        boolean usb = isOn(c, USB);
        boolean wireless = isOn(c, WIRELESS);
        long now = SystemClock.elapsedRealtime();
        String did = "";
        if (usb) {
            USB_ASKS.on();
        }
        if (wireless) {
            WIRELESS_ASKS.on();
        }
        try {
            // USB debugging keeps adbd (and a fixed port opened with `adb tcpip`) alive while
            // wireless debugging is off.
            if (!usb && USB_ASKS.may("", now)) {
                Settings.Global.putInt(c.getContentResolver(), USB, 1);
                did += " usb-debugging:on";
            }
            // Android refuses wireless debugging without wifi, so it is only asked for on wifi.
            if (wifi != null && !wireless && WIRELESS_ASKS.may(wifi.toString(), now)) {
                Settings.Global.putInt(c.getContentResolver(), WIRELESS, 1);
                did += " wireless-debugging:on";
            }
        } catch (SecurityException e) {
            did = " REFUSED: grant WRITE_SECURE_SETTINGS from adb";
        }
        if (wifi != null && !wireless && needsApproval()) {
            did += " (Android undoes it: someone must accept this wifi network on the screen)";
        }
        String line = stamp() + " " + why + ": wifi=" + (wifi != null) + " usb=" + usb + " wireless="
                + wireless + " ->" + (did.isEmpty() ? " nothing to do" : did);
        Log.i(TAG, line);
        prefs(c).edit().putString("last", line).apply();
        // The screen keeps what changed something and the rare triggers, not every quiet tick.
        if (!did.isEmpty() || why.startsWith("boot") || why.equals("opened")) {
            remember(c, line);
        }
    }

    static boolean isOn(Context c, String setting) {
        return Settings.Global.getInt(c.getContentResolver(), setting, 0) == 1;
    }

    /** Whether Android keeps undoing wireless debugging on this network, which only a person settles. */
    static boolean needsApproval() {
        return WIRELESS_ASKS.undone();
    }

    static boolean onWifi(Context c) {
        return wifi(c) != null;
    }

    private static Network wifi(Context c) {
        ConnectivityManager cm = c.getSystemService(ConnectivityManager.class);
        for (Network n : cm.getAllNetworks()) {
            NetworkCapabilities caps = cm.getNetworkCapabilities(n);
            if (caps != null && caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) {
                return n;
            }
        }
        return null;
    }

    /**
     * Two jobs the system keeps across reboots: one every 15 minutes whatever the network, one
     * that runs when wifi is there and asks for itself again a few minutes later.
     */
    static void schedule(Context c) {
        JobScheduler js = c.getSystemService(JobScheduler.class);
        if (refusesServices(c)) {
            js.cancelAll();
            return;
        }
        ComponentName job = new ComponentName(c, KeepJob.class);
        if (js.getPendingJob(JOB_PERIODIC) == null) {
            js.schedule(new JobInfo.Builder(JOB_PERIODIC, job)
                    .setPeriodic(15 * 60 * 1000L)
                    .setPersisted(true)
                    .build());
        }
        if (js.getPendingJob(JOB_ON_WIFI) == null) {
            scheduleOnWifi(c, 0);
        }
    }

    static void scheduleOnWifi(Context c, long delayMs) {
        JobScheduler js = c.getSystemService(JobScheduler.class);
        js.schedule(new JobInfo.Builder(JOB_ON_WIFI, new ComponentName(c, KeepJob.class))
                .setRequiredNetwork(new NetworkRequest.Builder()
                        .addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build())
                .setMinimumLatency(delayMs)
                .setPersisted(true)
                .build());
    }

    /**
     * One exact alarm, re-armed by its own receiver: the trigger with no process to kill. And behind
     * it the one that opens {@link WakeActivity}, which this puts off each time.
     */
    static void armAlarm(Context c) {
        set(c, ALARM_MS, PendingIntent.getBroadcast(c, 0, own(c, AlarmReceiver.class),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE));
        set(c, LAST_RESORT_MS, PendingIntent.getActivity(c, 0,
                own(c, WakeActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NO_ANIMATION),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE,
                ActivityOptions.makeBasic().setPendingIntentCreatorBackgroundActivityStartMode(
                        ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED).toBundle()));
    }

    /** {@link Soon}'s: exact, and of the kind that does not wake the phone. */
    static Soon.Alarm soon(Context c) {
        AlarmManager am = c.getSystemService(AlarmManager.class);
        PendingIntent pi = PendingIntent.getBroadcast(c, 1, own(c, AlarmReceiver.class).setAction(SOON),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        return new Soon.Alarm() {
            @Override
            public void in(long ms) {
                am.setExact(AlarmManager.ELAPSED_REALTIME, SystemClock.elapsedRealtime() + ms, pi);
            }

            @Override
            public void cancel() {
                am.cancel(pi);
            }
        };
    }

    static boolean wantsSoon(Context c) {
        return Soon.wanted(refusesServices(c), c.getSystemService(AlarmManager.class).canScheduleExactAlarms(), true);
    }

    /** For a part of this app, also when a vendor's manager has marked it as stopped. */
    private static Intent own(Context c, Class<?> part) {
        return new Intent(c, part).addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES);
    }

    private static void set(Context c, long inMs, PendingIntent pi) {
        AlarmManager am = c.getSystemService(AlarmManager.class);
        long at = SystemClock.elapsedRealtime() + inMs;
        if (am.canScheduleExactAlarms()) {
            am.setExactAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, at, pi);
        } else {
            am.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, at, pi);
        }
    }

    /** Starts the foreground service; a refusal by the system is written on the screen. */
    static void ensureService(Context c, String why) {
        if (resting(c)) {
            Log.w(TAG, why + ": resting after three crashes in a row");
            return;
        }
        try {
            c.startForegroundService(new Intent(c, KeepService.class).putExtra("why", why));
        } catch (IllegalStateException | SecurityException e) {
            String line = stamp() + " " + why + ": service NOT started: " + e;
            Log.w(TAG, line);
            remember(c, line);
        }
    }

    static String stamp() {
        return new SimpleDateFormat("MM-dd HH:mm:ss", Locale.US).format(new Date());
    }

    static SharedPreferences prefs(Context c) {
        return prefs(c, PREFS);
    }

    /** A file of settings that can be read before the first unlock after a boot. */
    static SharedPreferences prefs(Context c, String name) {
        return c.createDeviceProtectedStorageContext().getSharedPreferences(name, Context.MODE_PRIVATE);
    }

    /** Written at once, because the process is about to end. */
    static void crashed(Context c, Throwable e) {
        String line = stamp() + " " + e;
        long now = System.currentTimeMillis();
        int row = Math.abs(now - prefs(c).getLong("crashed-at", 0)) < CRASH_ROW_MS ? prefs(c).getInt("crashes", 0) : 0;
        prefs(c).edit().putString("crash", line.split("\n")[0]).putInt("crashes", row + 1)
                .putLong("crashed-at", now).commit();
    }

    /**
     * After three crashes in a row the service and the screen are left out until the next alarm, so
     * something that always crashes is tried every five minutes and not without pause. The two
     * switches are still written meanwhile.
     */
    static boolean resting(Context c) {
        return prefs(c).getInt("crashes", 0) >= 3
                && Math.abs(System.currentTimeMillis() - prefs(c).getLong("crashed-at", 0)) < REST_MS;
    }

    /** Keeps the last 40 lines for the screen of the app. */
    static void remember(Context c, String line) {
        String[] kept = (line + "\n" + prefs(c).getString("lines", "")).split("\n");
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < kept.length && i < 40; i++) {
            sb.append(kept[i]).append('\n');
        }
        prefs(c).edit().putString("lines", sb.toString()).apply();
    }
}
