package io.nebulosa.adblazarus;

import android.Manifest;
import android.app.AlarmManager;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.BatteryManager;
import android.os.PowerManager;
import android.os.SystemClock;
import android.os.UserManager;
import android.provider.Settings;

/** One line of name=value about the phone and this app, for whoever looks from far away. */
final class Status {
    private Status() {}

    static String text(Context c) {
        PackageManager pm = c.getPackageManager();
        String version;
        try {
            version = pm.getPackageInfo(c.getPackageName(), 0).versionName;
        } catch (PackageManager.NameNotFoundException e) {
            throw new IllegalStateException("this app is not installed?", e);
        }
        BatteryManager battery = c.getSystemService(BatteryManager.class);
        PowerManager power = c.getSystemService(PowerManager.class);
        return "version=" + version
                + " up=" + SystemClock.elapsedRealtime() / 60_000 + "min"
                + " unlocked=" + yes(c.getSystemService(UserManager.class).isUserUnlocked())
                + " battery=" + battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) + "%"
                + " charging=" + yes(battery.isCharging())
                + " saver=" + yes(power.isPowerSaveMode())
                + " wifi=" + (Enabler.onWifi(c) ? "connected"
                        : Settings.Global.getInt(c.getContentResolver(), "airplane_mode_on", 0) == 1 ? "airplane"
                        : Settings.Global.getInt(c.getContentResolver(), "wifi_on", 0) == 0 ? "off" : "none")
                + " usb=" + yes(Enabler.isOn(c, Enabler.USB))
                + " wireless=" + (Enabler.isOn(c, Enabler.WIRELESS) ? "yes"
                        : Enabler.needsApproval() ? "asks-on-screen" : "no")
                + " may-switch=" + yes(c.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS)
                        == PackageManager.PERMISSION_GRANTED)
                + " no-battery-limits=" + yes(power.isIgnoringBatteryOptimizations(c.getPackageName()))
                + " exact-alarms=" + yes(c.getSystemService(AlarmManager.class).canScheduleExactAlarms())
                + " restricted=" + yes(Enabler.restricted(c))
                + " last-resort=" + yes(Settings.canDrawOverlays(c))
                + " never-unused=" + yes(pm.isAutoRevokeWhitelisted())
                + " wifi-back=" + WifiBack.status(c)
                + RemoteAccess.of(c).status()
                + " crash=" + Enabler.prefs(c).getString("crash", "none").replace(' ', '_');
    }

    private static String yes(boolean b) {
        return b ? "yes" : "no";
    }
}
