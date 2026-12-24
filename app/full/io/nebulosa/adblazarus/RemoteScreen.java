package io.nebulosa.adblazarus;

import android.Manifest;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.Switch;
import android.widget.TextView;

import io.nebulosa.adblazarus.tunnel.TunnelSettings;

import java.security.GeneralSecurityException;

/** Remote access on the app's screen: its switch, its state, its settings and this phone's key. */
class RemoteScreen {
    private static final String OFFERED = "offered";

    private final MainActivity activity;
    private final RemoteAccess remote;
    private final Switch onOff;
    private final TextView state;
    private String offered;
    private AlertDialog question;

    RemoteScreen(MainActivity activity, LinearLayout page) {
        this.activity = activity;
        remote = RemoteAccess.of(activity);
        onOff = new Switch(activity);
        onOff.setText("Remote access");
        onOff.setTextSize(22);
        onOff.setMinHeight(144);
        onOff.setOnClickListener(v -> flip(onOff.isChecked()));
        page.addView(onOff);
        state = activity.text(page, 16);
        button(page, "Paste settings", this::paste);
        button(page, "Send this phone's key", this::sendKey);
        button(page, "Copy this phone's key", this::copyKey);
    }

    /** A settings link, or the notification's button. */
    void open(Intent intent) {
        if (Intent.ACTION_VIEW.equals(intent.getAction())) {
            offer(intent.getDataString());
        } else if (MainActivity.TURN_OFF.equals(intent.getAction()) && remote.isOn()) {
            askToTurnOff();
        }
    }

    /** Android makes the screen again when it turns, and an open question must not be lost with it. */
    void save(Bundle out) {
        out.putString(OFFERED, question != null && question.isShowing() ? offered : null);
    }

    void restore(Bundle saved) {
        if (saved.getString(OFFERED) != null) {
            offer(saved.getString(OFFERED));
        }
    }

    void close() {
        if (question != null) {
            question.dismiss();
        }
    }

    void show() {
        TunnelSettings s = remote.settings();
        onOff.setEnabled(s != null);
        onOff.setChecked(remote.isOn());
        String error = remote.lastError();
        state.setText("State: " + remote.state()
                + "\nWireless debugging port: "
                + (remote.adbPort() > 0 ? String.valueOf(remote.adbPort())
                        : remote.isOn() ? "not found (is wireless debugging on?)" : "looked for while on")
                + (remote.pairingCodeOnScreen() ? "\nPairing: a code is on the screen" : "")
                + "\nLast error: " + (error.isEmpty() ? "none" : error)
                + "\nRelay: " + (s == null ? "none, paste the settings you were sent"
                        : s.user + "@" + s.host + ":" + s.port + ", port " + s.listenPort)
                + "\n\nHow the port was looked for:\n" + remote.diary() + "\n");
    }

    private void flip(boolean on) {
        if (!on) {
            askToTurnOff();
            show();
            return;
        }
        remote.set(true);
        // The notification says it is on, whatever else is on the screen.
        if (activity.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
            activity.requestPermissions(new String[] {Manifest.permission.POST_NOTIFICATIONS}, 1);
        }
        Enabler.ensureService(activity, "remote access");
        show();
    }

    /** Off is one touch away and one question: whoever uses it from far away cannot switch it on again. */
    private void askToTurnOff() {
        ask(new AlertDialog.Builder(activity)
                .setTitle("Turn off remote access?")
                .setMessage("The person who helps you with this phone will no longer reach it, and only "
                        + "someone holding the phone can switch it on again.")
                .setPositiveButton("Turn off", (d, w) -> {
                    remote.set(false);
                    Enabler.ensureService(activity, "remote access");
                    show();
                })
                .setNegativeButton("Keep it on", null));
    }

    private void ask(AlertDialog.Builder b) {
        close();
        offered = null;
        question = b.show();
    }

    private void paste() {
        ClipData clip = activity.getSystemService(ClipboardManager.class).getPrimaryClip();
        offer(clip == null || clip.getItemCount() == 0 ? ""
                : String.valueOf(clip.getItemAt(0).coerceToText(activity)));
    }

    /** Any page can open a link, so new settings are shown and agreed to, and never switch it on. */
    private void offer(String text) {
        TunnelSettings s;
        try {
            s = TunnelSettings.parse(text);
        } catch (IllegalArgumentException e) {
            ask(new AlertDialog.Builder(activity).setTitle("Not usable").setMessage(e.getMessage())
                    .setPositiveButton("OK", null));
            return;
        }
        ask(new AlertDialog.Builder(activity)
                .setTitle("Use this relay?")
                .setMessage("Whoever runs it can reach this phone's debugging port while remote access is on. "
                        + "Accept only settings you asked for.\n\n" + s.user + "@" + s.host + ":" + s.port
                        + "\nport " + s.listenPort + "\n" + s.pin.fingerprint())
                .setPositiveButton("Use it", (d, w) -> {
                    remote.use(s);
                    show();
                })
                .setNegativeButton("No", null));
        offered = text;
    }

    private void sendKey() {
        String key = key();
        if (key != null) {
            activity.startActivity(Intent.createChooser(new Intent(Intent.ACTION_SEND).setType("text/plain")
                    .putExtra(Intent.EXTRA_TEXT, key), null));
        }
    }

    private void copyKey() {
        String key = key();
        if (key != null) {
            activity.getSystemService(ClipboardManager.class).setPrimaryClip(ClipData.newPlainText("key", key));
        }
    }

    private String key() {
        try {
            return PhoneKey.get().publicLine("adb-lazarus");
        } catch (GeneralSecurityException e) {
            ask(new AlertDialog.Builder(activity).setTitle("No key").setMessage(String.valueOf(e.getMessage()))
                    .setPositiveButton("OK", null));
            return null;
        }
    }

    private void button(LinearLayout page, String label, Runnable does) {
        Button b = new Button(activity);
        b.setText(label);
        b.setAllCaps(false);
        b.setOnClickListener(v -> does.run());
        page.addView(b);
    }
}
