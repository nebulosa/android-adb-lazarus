package io.nebulosa.adblazarus;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * The app's screen for someone who holds adb and not the phone. Only adb's shell can send to it: the
 * manifest asks the sender for DUMP, which no app gets unless adb grants it. The answer is the
 * broadcast's result:
 *
 * <pre>adb shell am broadcast --include-stopped-packages -n io.nebulosa.adblazarus/.ShellReceiver --es do status</pre>
 */
public final class ShellReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        String what = String.valueOf(intent.getStringExtra("do"));
        try {
            if (what.equals("check")) {
                Enabler.wake(context, "shell");
            } else if (!what.equals("status")) {
                setResultData(RemoteAccess.of(context).command(what, intent.getStringExtra("arg")));
                return;
            }
            setResultData(Status.text(context));
        } catch (IllegalArgumentException e) {
            setResultCode(1);
            setResultData("refused: " + e.getMessage());
        }
    }
}
