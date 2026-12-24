package io.nebulosa.adblazarus.tunnel;

/**
 * Whether adbd listens while Android's switch says it is on, and when to switch it off and on again:
 * after three checks in a row with no answer, and not twice within a quarter of an hour.
 */
public final class AdbdHealth {
    static final int PATIENCE = 3;
    static final long BETWEEN_MS = 15 * 60_000L;

    private int silent;
    private boolean kicked;
    private long kickedAt;

    /** The switch is off, or there is no wifi for it: silence means nothing. */
    public void off() {
        silent = 0;
    }

    public void answered() {
        silent = 0;
    }

    /** One more check with no answer: whether to switch it off and on now. */
    public boolean silent(long now) {
        silent++;
        if (silent < PATIENCE || kicked && now - kickedAt < BETWEEN_MS) {
            return false;
        }
        silent = 0;
        kicked = true;
        kickedAt = now;
        return true;
    }
}
