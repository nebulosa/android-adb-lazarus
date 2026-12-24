package io.nebulosa.adblazarus;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.view.KeyEvent;
import android.view.MotionEvent;

/**
 * A black screen over everything, the lock too, while {@link WifiBack} has the display lit: so whoever
 * touches it is noticed, and finds the phone as it was. Android lets it open with SYSTEM_ALERT_WINDOW.
 */
public final class LitActivity extends Activity {
    private static LitActivity shown;
    private static boolean wanted;
    private static boolean touched;

    static void open(Context c) {
        wanted = true;
        touched = false;
        c.startActivity(new Intent(c, LitActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NO_ANIMATION));
    }

    static boolean touched() {
        return touched;
    }

    static void close() {
        wanted = false;
        if (shown != null) {
            shown.finishAndRemoveTask();
        }
    }

    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        if (wanted) {
            shown = this;
        } else {
            finishAndRemoveTask();
        }
    }

    // Not onUserInteraction: Android calls that one too when it pauses a screen by itself.
    @Override
    public boolean dispatchTouchEvent(MotionEvent e) {
        return somebody();
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent e) {
        return somebody();
    }

    private static boolean somebody() {
        touched = true;
        close();
        return true;
    }

    @Override
    protected void onDestroy() {
        if (shown == this) {
            shown = null;
        }
        super.onDestroy();
    }
}
