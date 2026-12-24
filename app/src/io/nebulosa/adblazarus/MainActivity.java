package io.nebulosa.adblazarus;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/**
 * Opening the app runs the check once and arms every trigger. The screen has remote access on top,
 * in the build that has it, and below it what the checks did.
 */
public final class MainActivity extends Activity {
    static final String TURN_OFF = "io.nebulosa.adblazarus.TURN_OFF";

    private final Handler handler = new Handler(Looper.getMainLooper());
    private RemoteAccess.Screen remote;
    private TextView log;
    private final Runnable refresh = new Runnable() {
        @Override
        public void run() {
            show();
            handler.postDelayed(this, 1_000L);
        }
    };

    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        Enabler.wake(this, "opened");

        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setPadding(32, 32, 32, 32);
        if (Enabler.resting(this)) {
            text(page, 16).setText("ADB Lazarus crashed three times in a row and rests for a few minutes:\n"
                    + Enabler.prefs(this).getString("crash", ""));
            setContentView(page);
            return;
        }
        remote = new RemoteAccess.Screen(this, page);
        log = text(page, 13);
        ScrollView scroll = new ScrollView(this);
        scroll.setFitsSystemWindows(true);
        scroll.addView(page);
        setContentView(scroll);
        if (saved == null) {
            remote.open(getIntent());
        } else {
            remote.restore(saved);
        }
    }

    @Override
    protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        if (remote != null) {
            remote.save(out);
        }
    }

    @Override
    protected void onDestroy() {
        if (remote != null) {
            remote.close();
        }
        super.onDestroy();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        if (remote != null) {
            remote.open(intent);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (remote != null) {
            refresh.run();
        }
    }

    @Override
    protected void onPause() {
        handler.removeCallbacks(refresh);
        super.onPause();
    }

    private void show() {
        remote.show();
        log.setText("\nKeeps USB and wireless debugging on: at boot, when wifi connects, when one is switched "
                + "off, every 2 minutes (service) and every 5 minutes (alarm).\n\nLast check: "
                + Enabler.prefs(this).getString("last", "none") + "\n\n"
                + Enabler.prefs(this).getString("lines", ""));
    }

    @Override
    public void onRequestPermissionsResult(int request, String[] names, int[] results) {
        super.onRequestPermissionsResult(request, names, results);
        Enabler.ensureService(this, "notifications"); // shows the notification again, now that it may
    }

    TextView text(LinearLayout page, int size) {
        TextView t = new TextView(this);
        t.setTextSize(size);
        t.setTextIsSelectable(true);
        page.addView(t);
        return t;
    }
}
