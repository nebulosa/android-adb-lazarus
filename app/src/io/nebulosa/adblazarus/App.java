package io.nebulosa.adblazarus;

import android.app.Application;
import android.os.Process;
import android.util.Log;

/**
 * Turns a crash into a quiet end of the process. Android marks an app that crashes twice within a
 * minute as bad and gives it no alarm, job or broadcast until a person opens it; a process that
 * only ends keeps them all, so the next trigger starts it again. The crash is written down first.
 */
public final class App extends Application {
    @Override
    public void onCreate() {
        super.onCreate();
        Thread.setDefaultUncaughtExceptionHandler((thread, e) -> {
            try {
                Log.e(Enabler.TAG, "crashed on " + thread.getName(), e);
                Enabler.armAlarm(this);
                Enabler.crashed(this, e);
            } finally {
                Process.killProcess(Process.myPid());
            }
        });
        WifiBack.giveBack(this);
    }
}
