package io.nebulosa.adblazarus;

import java.util.ArrayList;
import java.util.List;

/** How the wifi is brought back, on a phone and a clock of its own. Run by the tunnel's UnitTests. */
public final class RejoinTests {
    private RejoinTests() {}

    private static final class Fake implements Rejoin.Phone {
        boolean enabled = true;
        boolean joined;
        boolean busy;
        boolean mayScan = true;
        boolean refuses;
        boolean mayLight = true;
        boolean lit;
        boolean staysDark;
        boolean touched;
        /** How many scans, or seconds of light, it takes; -1 for never. */
        int joinsAtScan = -1;
        int joinsAfterLight = -1;
        long now;
        long next;
        int scans;
        final List<Long> lights = new ArrayList<>();
        int letGo;
        int ended;
        /** What was borrowed went back with the display still on. */
        boolean endedLit;
        long goesOffAt = Long.MAX_VALUE;
        final Rejoin rejoin = new Rejoin(this);

        @Override public boolean enabled() { return enabled; }
        @Override public boolean joined() { return joined; }
        @Override public boolean busy() { return busy || lit; }
        @Override public boolean inCall() { return busy; }
        @Override public boolean mayScan() { return mayScan; }
        @Override public boolean mayLight() { return mayLight; }
        @Override public boolean isLit() { return lit; }
        @Override public boolean touched() { return touched; }
        @Override public void say(String what) {}

        @Override public boolean scan() {
            if (refuses && !lit) {
                return false;
            }
            scans++;
            joined |= scans == joinsAtScan;
            return true;
        }

        @Override public void light() {
            lights.add(now);
            lit = !staysDark;
            goesOffAt = Long.MAX_VALUE;
        }

        @Override public void letGo() {
            letGo++;
            goesOffAt = now + 45_000;
        }

        @Override public void end() {
            ended++;
            endedLit |= lit;
        }

        /** The service: the alarm every five minutes, and in between what was asked for. */
        void run(long ms) {
            for (long end = now + ms; now < end; now += 1000) {
                lit &= now < goesOffAt || touched || busy;
                boolean alarm = now % 300_000 == 0 && rejoin.rests();
                if (alarm || next != 0 && now >= next) {
                    long in = rejoin.next(now);
                    next = in == 0 ? 0 : now + in;
                }
                if (lit && !lights.isEmpty() && joinsAfterLight >= 0
                        && now - lights.get(lights.size() - 1) >= joinsAfterLight * 1000L) {
                    joined = true;
                }
            }
        }
    }

    private static final long MIN = 60_000L;

    public static void run() {
        oneScanIsEnough();
        aSecondScanBeforeTheDisplay();
        thenTheDisplayAndItGoesOffAgain();
        refusedInDozeItGoesStraightToTheDisplay();
        withoutLocationOnlyTheDisplay();
        withNothingGrantedItDoesNothing();
        switchedOffOnPurposeNothing();
        joinedNothing();
        neverOverAPersonNorACall();
        aPersonWhoTakesThePhoneKeepsTheDisplay();
        aDisplayThatDoesNotComeOnIsNotWaitedFor();
        aDisplayThatDoesNotGoOffIsNotWaitedForForEver();
        awayFromHomeItAsksLessAndLess();
        backHomeItStartsAfresh();
        stoppedInTheMiddleItDoesNotLeaveTheDisplayOn();
    }

    private static void oneScanIsEnough() {
        Fake p = new Fake();
        p.joinsAtScan = 1;
        p.run(10 * MIN);
        is(1, p.scans);
        is(0, p.lights.size());
        is(true, p.rejoin.rests());
    }

    private static void aSecondScanBeforeTheDisplay() {
        Fake p = new Fake();
        p.joinsAtScan = 2;
        p.run(10 * MIN);
        is(2, p.scans);
        is(0, p.lights.size());
    }

    private static void thenTheDisplayAndItGoesOffAgain() {
        Fake p = new Fake();
        p.joinsAfterLight = 3;
        p.run(2 * MIN);
        is(1, p.lights.size());
        is(2 * Rejoin.CHECK_MS, p.lights.get(0));
        is(true, p.joined);
        is(1, p.letGo);
        is(1, p.ended);
        is(false, p.endedLit); // only once it is off
    }

    private static void refusedInDozeItGoesStraightToTheDisplay() {
        Fake p = new Fake();
        p.refuses = true;
        p.joinsAfterLight = 3;
        p.run(MIN);
        is(0L, p.lights.get(0));
        is(1, p.ended);
        p = new Fake();
        p.refuses = true;
        p.run(Rejoin.LIT_MS + 5000);
        is(1, p.scans); // the display ends Doze: then one is heard
        is(1, p.letGo);
    }

    private static void withoutLocationOnlyTheDisplay() {
        Fake p = new Fake();
        p.mayScan = false;
        p.joinsAfterLight = 2;
        p.run(MIN);
        is(0, p.scans);
        is(1, p.lights.size());
        is(1, p.ended);
    }

    private static void withNothingGrantedItDoesNothing() {
        Fake p = new Fake();
        p.mayScan = false;
        p.mayLight = false;
        p.run(600 * MIN);
        is(0, p.scans + p.lights.size());
        p = new Fake();
        p.mayLight = false;
        p.run(3 * MIN);
        is(2, p.scans);
        is(0, p.lights.size());
    }

    private static void switchedOffOnPurposeNothing() {
        Fake p = new Fake();
        p.enabled = false;
        p.run(600 * MIN);
        is(0, p.scans + p.lights.size());
        // And switched off between two scans.
        p = new Fake();
        p.run(1000);
        p.enabled = false;
        p.run(600 * MIN);
        is(1, p.scans);
        is(0, p.lights.size());
    }

    private static void joinedNothing() {
        Fake p = new Fake();
        p.joined = true;
        p.run(600 * MIN);
        is(0, p.scans + p.lights.size());
    }

    private static void neverOverAPersonNorACall() {
        Fake p = new Fake();
        p.busy = true;
        p.run(600 * MIN);
        is(0, p.scans + p.lights.size());
        // It was not a failure: the next alarm finds it free.
        p.busy = false;
        p.joinsAtScan = 1;
        p.run(6 * MIN);
        is(1, p.scans);
        // Somebody takes it between two scans.
        p = new Fake();
        p.run(1000);
        p.busy = true;
        p.run(4 * MIN);
        is(1, p.scans);
        is(0, p.lights.size());
    }

    private static void aPersonWhoTakesThePhoneKeepsTheDisplay() {
        // While it is lit, and while it is going off.
        for (long after : new long[] {4000, 30_000}) {
            for (boolean call : new boolean[] {false, true}) {
                Fake p = new Fake();
                p.mayScan = false;
                p.run(after);
                p.touched = !call;
                p.busy = call;
                p.run(2000);
                is(1, p.ended); // at once, with the display on
                is(true, p.endedLit);
                p.run(MIN);
                is(1, p.ended);
                is(1, p.letGo);
                is(true, p.lit);
                is(true, p.rejoin.rests());
            }
        }
        // Or switches it off.
        Fake p = new Fake();
        p.mayScan = false;
        p.run(5000);
        p.lit = false;
        p.run(MIN);
        is(1, p.ended);
        is(1, p.lights.size());
    }

    private static void aDisplayThatDoesNotComeOnIsNotWaitedFor() {
        Fake p = new Fake();
        p.mayScan = false;
        p.staysDark = true;
        p.run(10_000);
        is(true, p.rejoin.rests());
        is(1, p.ended);
    }

    /** Something else keeps it on: what was borrowed goes back all the same. */
    private static void aDisplayThatDoesNotGoOffIsNotWaitedForForEver() {
        Fake p = new Fake();
        p.mayScan = false;
        p.run(20_000);
        p.goesOffAt = Long.MAX_VALUE;
        p.run(Rejoin.GOES_OFF_MS);
        is(1, p.ended);
        is(true, p.rejoin.rests());
    }

    private static void awayFromHomeItAsksLessAndLess() {
        Fake p = new Fake();
        p.run(24 * 60 * MIN);
        long last = 0;
        for (int i = 1; i < p.lights.size(); i++) {
            long wait = p.lights.get(i) - p.lights.get(i - 1);
            is(true, wait >= last - 10 * MIN);
            last = wait;
        }
        is(true, p.lights.get(1) - p.lights.get(0) <= 6 * MIN);
        is(true, last >= 115 * MIN);
        is(true, p.lights.size() < 18);
        is(p.lights.size(), p.ended);
        is(false, p.endedLit);
    }

    private static void backHomeItStartsAfresh() {
        Fake p = new Fake();
        p.run(10 * 60 * MIN);
        p.joined = true;
        p.run(10 * MIN);
        p.joined = false;
        p.scans = 0;
        p.joinsAtScan = 1;
        p.run(6 * MIN);
        is(1, p.scans);
    }

    private static void stoppedInTheMiddleItDoesNotLeaveTheDisplayOn() {
        Fake p = new Fake();
        p.mayScan = false;
        p.run(3000);
        p.rejoin.stop();
        is(1, p.letGo);
        p.rejoin.stop();
        is(1, p.letGo);
    }

    private static void is(Object want, Object got) {
        if (!want.toString().equals(got.toString())) {
            throw new AssertionError("wanted " + want + ", got " + got);
        }
    }
}
