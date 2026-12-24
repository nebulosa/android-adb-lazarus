package io.nebulosa.adblazarus;

/**
 * Brings the wifi back on a phone that sleeps. With the display off Android looks for its networks
 * in a way that some phones never hear of, and they stay off until somebody lights the display. So,
 * a round: a scan, 20 s later another, and if that is not enough, or not allowed as in deep Doze,
 * the display for some seconds. Each round that fails puts the next one further off, for a phone
 * that is only away from home.
 */
final class Rejoin {
    /** What a scan gets to bring it back. */
    static final long CHECK_MS = 20_000L;
    /** And the display. */
    static final long LIT_MS = 15_000L;
    /** Longer than the phone's own time for it: something else keeps the display on. */
    static final long GOES_OFF_MS = 11 * 60_000L;
    private static final long LOOK_MS = 1000L;
    /** By then the display is on or will not be. */
    private static final long COMES_ON_MS = 3000L;
    /** A minute less than the alarms they are to meet. */
    private static final int[] WAIT_MIN = {4, 9, 19, 39, 79, 119};

    interface Phone {
        /** The wifi is switched on. */
        boolean enabled();

        boolean joined();

        /** Somebody may be using it: the display is on, or there is a call. */
        boolean busy();

        boolean inCall();

        boolean mayScan();

        /** @return false when Android refused it */
        boolean scan();

        boolean mayLight();

        void light();

        boolean isLit();

        /** Somebody touched the display since {@link #light}. */
        boolean touched();

        /** The end of {@link #light}: from here on it goes off by itself. */
        void letGo();

        /** It is off, or somebody has it: everything as it was before {@link #light}. */
        void end();

        void say(String what);
    }

    private enum Step { REST, SCANNED, SCANNED_TWICE, LIT, GOING_OFF }

    private final Phone phone;
    private Step step = Step.REST;
    private long litAt;
    private boolean scannedLit;
    private int failed;
    private long failedAt;

    Rejoin(Phone phone) {
        this.phone = phone;
    }

    /** No round is going on. */
    boolean rests() {
        return step == Step.REST;
    }

    /** @return in how long to ask again, or 0 when the next trigger is soon enough */
    long next(long now) {
        if (step == Step.LIT || step == Step.GOING_OFF) {
            return lit(now);
        }
        if (phone.joined()) {
            return joined();
        }
        if (!phone.enabled() || phone.busy()) {
            step = Step.REST;
            return 0;
        }
        if (step == Step.REST && failed > 0
                && now - failedAt < WAIT_MIN[Math.min(failed, WAIT_MIN.length) - 1] * 60_000L) {
            return 0;
        }
        if (step != Step.SCANNED_TWICE && phone.mayScan()) {
            boolean heard = phone.scan();
            phone.say(heard ? "asked for a scan" : "a scan was refused");
            if (heard) {
                step = step == Step.REST ? Step.SCANNED : Step.SCANNED_TWICE;
                return CHECK_MS;
            }
        } else if (step == Step.REST && !phone.mayLight()) {
            return 0; // nothing of this is switched on
        }
        if (!phone.mayLight()) {
            return failed(now);
        }
        phone.light();
        step = Step.LIT;
        litAt = now;
        scannedLit = false;
        return LOOK_MS;
    }

    private long lit(long now) {
        long on = now - litAt;
        boolean lit = phone.isLit();
        boolean over = step == Step.GOING_OFF;
        boolean taken = lit && (phone.touched() || phone.inCall());
        if (taken || !lit && (over || on >= COMES_ON_MS) || on >= GOES_OFF_MS) {
            if (taken) {
                phone.say("somebody has the phone: the display is left alone");
            }
            if (!over) {
                phone.letGo();
                if (phone.joined()) {
                    joined();
                } else if (!taken) {
                    phone.say("the display is off");
                    failed(now);
                }
            }
            phone.end();
            return rest();
        }
        if (!over && (phone.joined() || on >= LIT_MS)) {
            phone.letGo();
            if (phone.joined()) {
                joined();
            } else {
                failed(now);
            }
            step = Step.GOING_OFF;
        } else if (!over && on >= COMES_ON_MS && !scannedLit && phone.mayScan()) {
            scannedLit = true;
            phone.scan();
        }
        return LOOK_MS;
    }

    private long joined() {
        if (step != Step.REST) {
            phone.say("back after " + (step == Step.LIT ? "the display was lit"
                    : step == Step.SCANNED ? "a scan" : "a second scan"));
        }
        failed = 0;
        return rest();
    }

    private long failed(long now) {
        failed++;
        failedAt = now;
        phone.say("not back, " + failed + " in a row");
        return rest();
    }

    private long rest() {
        step = Step.REST;
        return 0;
    }

    /** The service ends. What {@link Phone#end} would do is left to whoever finds it undone. */
    void stop() {
        if (step == Step.LIT) {
            phone.letGo();
        }
        step = Step.REST;
    }
}
