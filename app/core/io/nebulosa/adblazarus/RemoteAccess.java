package io.nebulosa.adblazarus;

import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.widget.LinearLayout;

/** The core build has no remote access: the same calls as the full build's, and nothing behind them. */
final class RemoteAccess {
    private static final RemoteAccess ONLY = new RemoteAccess();

    private RemoteAccess() {}

    static RemoteAccess of(Context c) {
        return ONLY;
    }

    void watch(Runnable r) {}

    void check() {}

    void rest() {}

    boolean isOn() {
        return false;
    }

    String state() {
        return "";
    }

    String status() {
        return " build=core";
    }

    String command(String what, String arg) {
        throw new IllegalArgumentException("the core build knows status and check, not " + what);
    }

    /** The full build's part of the screen: here there is none. */
    static final class Screen {
        Screen(MainActivity activity, LinearLayout page) {}

        void open(Intent intent) {}

        void restore(Bundle saved) {}

        void save(Bundle out) {}

        void show() {}

        void close() {}
    }
}
