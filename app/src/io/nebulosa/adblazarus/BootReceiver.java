package io.nebulosa.adblazarus;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * At boot, before the first unlock and again after it, after an update of this app, and when the
 * clock is set: arm every trigger and check everything.
 */
public final class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        String action = String.valueOf(intent.getAction());
        Enabler.wake(context, "boot(" + action.substring(action.lastIndexOf('.') + 1) + ")");
    }
}
