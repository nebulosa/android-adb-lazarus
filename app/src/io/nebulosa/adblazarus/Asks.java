package io.nebulosa.adblazarus;

/**
 * How often a switch may be written back on. Android undoes the write on a wifi access point nobody
 * accepted for debugging, and asks on the screen each time: after three writes undone in a row on
 * the same network the next ones come every ten minutes, not at every trigger.
 */
final class Asks {
    static final int QUICK = 3;
    static final long SLOW_MS = 10 * 60 * 1000L;

    private String network = "";
    private int undone;
    private long last;

    /** The switch was seen on: whatever is written next starts afresh. */
    synchronized void on() {
        undone = 0;
    }

    /** The switch is off: whether to write it now. A yes is counted as a write. */
    synchronized boolean may(String on, long now) {
        if (!on.equals(network)) {
            network = on;
            undone = 0;
        }
        if (undone >= QUICK && now - last < SLOW_MS) {
            return false;
        }
        undone++;
        last = now;
        return true;
    }

    /** Whether the writes are being undone, which a person has to settle on the phone's screen. */
    synchronized boolean undone() {
        return undone >= QUICK;
    }
}
