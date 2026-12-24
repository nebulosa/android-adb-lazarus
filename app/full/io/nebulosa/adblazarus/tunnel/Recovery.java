package io.nebulosa.adblazarus.tunnel;

/**
 * When to keep the phone awake for a tunnel that is down. The waits between attempts stand still while the phone is
 * suspended, so the retry due in 2 s came with the next alarm, up to five minutes later. So it stays awake for
 * the first retries, {@link #MOST_MS} in all for each session that was lost, and never longer: what is left comes back
 * only with a session that held for a minute. A relay that is gone, or a port another holds for good, costs that
 * once, and the alarms do the rest.
 */
public final class Recovery {
    /** What keeps the phone awake. */
    public interface Lock {
        /** Awake for this long at most, whatever was asked before. */
        void hold(long ms);

        void release();
    }

    /** The relay may hold the port for the session before up to 80 s: the last try has to come after that. */
    public static final long MOST_MS = 90_000L;
    /** This long before the end one more attempt is made, whatever the wait it was in. */
    public static final long LAST_TRY_MS = 6_000L;
    private static final long GOOD_SESSION_MS = 60_000L;

    private final Lock lock;
    private long left;
    private long heldSince = -1;
    private long upSince = -1;

    /** @param left what {@link #left} said before this process started, or MOST_MS */
    public Recovery(Lock lock, long left) {
        this.lock = lock;
        this.left = left;
    }

    /** Told of every change of the tunnel or of the network, and at every check. */
    public void look(Tunnel.State state, boolean network, long now) {
        if (state == Tunnel.State.CONNECTED) {
            if (upSince < 0) {
                upSince = now;
            }
            free(now);
            refill(now);
            return;
        }
        refill(now);
        upSince = -1;
        if (state == Tunnel.State.OFF || !network) { // with no network a retry leads nowhere
            free(now);
        } else if (heldSince < 0 && left > 0) {
            heldSince = now;
            lock.hold(left);
        }
    }

    /** Nobody is left to mind the lock: it is let go, and not taken again before a good session. */
    public void rest(long now) {
        free(now);
        left = 0;
    }

    /** What is still to be used, to be kept for the next process: none of a hold that goes on. */
    public long left() {
        return heldSince < 0 ? left : 0;
    }

    private void free(long now) {
        if (heldSince >= 0) {
            left = Math.max(0, left - (now - heldSince));
            heldSince = -1;
            lock.release();
        }
    }

    private void refill(long now) {
        if (upSince >= 0 && now - upSince >= GOOD_SESSION_MS) {
            left = MOST_MS;
        }
    }
}
