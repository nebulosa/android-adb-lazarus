package io.nebulosa.adblazarus;

/**
 * "Stay awake while charging" keeps a display on for ever once it is lit. {@link WifiBack} switches it off
 * for as long as its own light lasts, and this puts the very value back. That value is on disk before the
 * setting is touched, so whoever finds it there, in whatever process, can finish the job.
 */
final class StayOn {
    static final int NONE = -1;

    interface Store {
        int setting();

        void set(int value);

        /** What the setting was, or {@link #NONE}. */
        int saved();

        /** On disk when it returns. */
        void save(int value);
    }

    private final Store store;

    StayOn(Store store) {
        this.store = store;
    }

    boolean pending() {
        return store.saved() != NONE;
    }

    void hold() {
        int value = store.setting();
        if (value != 0) { // with 0, what is saved, if anything, is still what goes back
            store.save(value);
            store.set(0);
        }
    }

    /** A value that is not our 0 was put there by somebody else since, and stays. */
    void restore() {
        int value = store.saved();
        if (value == NONE) {
            return;
        }
        if (store.setting() == 0) {
            store.set(value);
        }
        store.save(NONE);
    }
}
