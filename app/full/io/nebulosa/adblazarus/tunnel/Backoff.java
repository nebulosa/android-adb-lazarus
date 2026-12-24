package io.nebulosa.adblazarus.tunnel;

import java.util.concurrent.ThreadLocalRandom;
import java.util.function.DoubleSupplier;

/**
 * How long to wait before the next attempt: 2 s, doubled up to a minute, for ever. Each wait is
 * stretched or cut by up to a quarter at random, so phones that lost the same relay do not all come
 * back at the same moment, and two that want the same port do not keep meeting.
 */
final class Backoff {
    enum Failure {
        /** No network, no answer, a lost session, or the port still held by the session before. */
        NETWORK,
        /**
         * The relay refused this phone's key, or showed a host key that is not the pinned one. A
         * quick retry seldom helps, and a run of them looks like an attack to a relay that bans:
         * half a minute, doubled up to five.
         */
        REFUSED
    }

    private static final long FIRST_MS = 2_000L;
    private static final long MOST_MS = 60_000L;
    private static final long REFUSED_FIRST_MS = 30_000L;
    private static final long REFUSED_MOST_MS = 5 * 60_000L;

    private final DoubleSupplier random; // from 0 to 1
    private long delay = FIRST_MS;
    private long refusedDelay = REFUSED_FIRST_MS;

    Backoff() {
        this(() -> ThreadLocalRandom.current().nextDouble());
    }

    Backoff(DoubleSupplier random) {
        this.random = random;
    }

    long next(Failure why) {
        long now;
        if (why == Failure.REFUSED) {
            now = refusedDelay;
            refusedDelay = Math.min(refusedDelay * 2, REFUSED_MOST_MS);
        } else {
            now = delay;
            delay = Math.min(delay * 2, MOST_MS);
        }
        return (long) (now * (0.75 + random.getAsDouble() / 2));
    }

    /** A session that held for a minute was a good one; one that dropped at once was not. */
    void sessionLasted(long ms) {
        if (ms >= MOST_MS) {
            reset();
        }
    }

    void reset() {
        delay = FIRST_MS;
        refusedDelay = REFUSED_FIRST_MS;
    }
}
