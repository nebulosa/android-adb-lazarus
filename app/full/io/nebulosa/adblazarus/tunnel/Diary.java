package io.nebulosa.adblazarus.tunnel;

import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayDeque;
import java.util.Deque;

/**
 * What was tried to find adbd and what was seen, the last {@link #KEPT} lines of it: one look at it
 * from far away has to say which step failed. No address, name or code goes in it.
 */
public final class Diary {
    static final int KEPT = 60;
    private static final DateTimeFormatter CLOCK = DateTimeFormatter.ofPattern("HH:mm:ss");

    private final Deque<String> lines = new ArrayDeque<>();
    private String last = "";
    private int again;

    /** A line that repeats the one before it is counted, not written again. */
    public synchronized void add(String line) {
        if (line.equals(last)) {
            again++;
            return;
        }
        flush();
        last = line;
        lines.addLast(LocalTime.now().format(CLOCK) + " " + line);
        while (lines.size() > KEPT) {
            lines.removeFirst();
        }
    }

    public synchronized String text() {
        return String.join("\n", lines) + (again > 0 ? "\n  (the last line, " + again + " more times)" : "");
    }

    private void flush() {
        if (again > 0) {
            lines.addLast("  (that line, " + again + " more times)");
            again = 0;
        }
    }
}
