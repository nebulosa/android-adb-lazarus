package io.nebulosa.adblazarus;

/** How often a switch that Android undoes is written again. Run by the tunnel's UnitTests. */
public final class AsksTests {
    private AsksTests() {}

    public static void run() {
        Asks a = new Asks();
        for (int i = 0; i < Asks.QUICK; i++) {
            is(true, a.may("home", i));
        }
        is(true, a.undone());
        is(false, a.may("home", Asks.SLOW_MS));
        is(true, a.may("home", Asks.SLOW_MS + Asks.QUICK));
        is(true, a.may("another network", Asks.SLOW_MS + Asks.QUICK + 1)); // nobody undid it there yet
        is(false, a.undone());
        a.may("another network", 0);
        a.may("another network", 0);
        a.on();
        is(false, a.undone());
        is(true, a.may("another network", 1));
    }

    private static void is(boolean want, boolean got) {
        if (want != got) {
            throw new AssertionError("wanted " + want + ", got " + got);
        }
    }
}
