package io.nebulosa.adblazarus;

import android.app.Activity;
import android.os.Bundle;

/**
 * The last trigger: a screen with nothing on it, over before it could be seen. Some vendors' managers
 * refuse to start an app that is not running for a broadcast, a service or a job, and none seen so far refuses
 * a screen. Its alarm is put off by every other trigger, so it only rings when all of them failed.
 */
public final class WakeActivity extends Activity {
    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        Enabler.wake(this, "last-resort");
        finish();
    }
}
