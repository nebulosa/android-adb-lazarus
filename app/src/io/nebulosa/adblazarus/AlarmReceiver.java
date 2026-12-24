package io.nebulosa.adblazarus;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * Every five minutes, asleep or not: arm the next one, bring the service back, check everything. The
 * alarm of {@link Soon} does the same if the service is gone, and nothing if it is there.
 */
public final class AlarmReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        boolean soon = Enabler.SOON.equals(intent.getAction());
        if (!soon || !KeepService.lives()) {
            Enabler.wake(context, soon ? "alarm(soon)" : "alarm");
        }
    }
}
