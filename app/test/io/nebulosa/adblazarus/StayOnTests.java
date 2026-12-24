package io.nebulosa.adblazarus;

/** The setting that is borrowed, given back whatever happens. Run by the tunnel's UnitTests. */
public final class StayOnTests {
    private StayOnTests() {}

    private static final class Killed extends RuntimeException {
        private static final long serialVersionUID = 1;
    }

    /** The phone: what is here outlives the process, which ends before its n-th write. */
    private static final class Phone implements StayOn.Store {
        int setting;
        int saved = StayOn.NONE;
        int writes;
        int killedAt = -1;

        Phone(int setting) {
            this.setting = setting;
        }

        private void write() {
            if (writes++ == killedAt) {
                throw new Killed();
            }
        }

        @Override public int setting() { return setting; }
        @Override public int saved() { return saved; }

        @Override public void set(int value) {
            write();
            setting = value;
        }

        @Override public void save(int value) {
            write();
            saved = value;
        }
    }

    public static void run() {
        for (int value : new int[] {1, 2, 7, 15}) {
            Phone p = new Phone(value);
            new StayOn(p).hold();
            is(0, p.setting);
            is(value, p.saved);
            new StayOn(p).restore(); // by the same process or by another
            is(value, p.setting);
            is(StayOn.NONE, p.saved);
        }
        Phone off = new Phone(0);
        new StayOn(off).hold();
        new StayOn(off).restore();
        is(0, off.writes); // nothing to borrow, nothing written
        killedBeforeAnyWrite();
        killedTwice();
        whatSomebodyChangedStays();
    }

    private static void killedBeforeAnyWrite() {
        for (int at = 0; at < 4; at++) {
            Phone p = new Phone(15);
            p.killedAt = at;
            boolean killed = false;
            try {
                new StayOn(p).hold();
                new StayOn(p).restore();
            } catch (Killed expected) {
                killed = true;
            }
            is(true, killed);
            p.killedAt = -1;
            new StayOn(p).restore();
            is(15, p.setting);
            is(false, new StayOn(p).pending());
        }
    }

    private static void killedTwice() {
        Phone p = new Phone(15);
        new StayOn(p).hold(); // killed here, and the next one lights again before it gave it back
        new StayOn(p).hold();
        is(15, p.saved);
        new StayOn(p).restore();
        is(15, p.setting);
    }

    private static void whatSomebodyChangedStays() {
        Phone p = new Phone(15);
        new StayOn(p).hold();
        p.setting = 3;
        new StayOn(p).restore();
        is(3, p.setting);
        is(false, new StayOn(p).pending());
        new StayOn(p).hold(); // and from then on it is theirs that is given back
        new StayOn(p).restore();
        is(3, p.setting);
    }

    private static void is(Object want, Object got) {
        if (!want.equals(got)) {
            throw new AssertionError("wanted " + want + ", got " + got);
        }
    }
}
