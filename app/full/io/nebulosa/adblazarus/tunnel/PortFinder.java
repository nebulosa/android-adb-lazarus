package io.nebulosa.adblazarus.tunnel;

import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.function.IntConsumer;
import java.util.function.Supplier;

/**
 * Finds the two ports of this phone's adbd by asking the phone itself. Both are random (Android
 * binds port 0) and listen on every address of the phone, so they are reached at 127.0.0.1. mDNS
 * announces them too, but some phones' mDNS answers nothing: what it says is only tried first.
 *
 * <p>A port is believed by what it answers, never because it is open. To adb's own greeting, CNXN:
 * <ul><li>wireless debugging answers STLS, adb's «go on in TLS»;
 * <li>a TLS server, which the pairing service is, answers with a TLS alert;
 * <li>anything else is neither.</ul>
 * Which TLS server is the pairing one is settled by the pairing itself: the computer's own first
 * message is offered to each, and the one that goes on with it is joined to the computer.
 */
public final class PortFinder {
    enum Speaks { ADB, TLS, OTHER, NOBODY }

    /** A connection to the pairing service, and what it has already answered. */
    static final class Pairing {
        final Socket socket;
        final byte[] answered;

        Pairing(Socket socket, byte[] answered) {
            this.socket = socket;
            this.answered = answered;
        }
    }

    /** Linux gives a port nobody chose from this range; the rest is looked at only when it held none. */
    private static final int FIRST = 30_000;
    private static final int LAST = 61_000;
    private static final int THREADS = 8;
    private static final int CONNECT_MS = 400;
    private static final int ANSWER_MS = 1_500;
    /** A search that just ended without adbd is not repeated for each connection adb retries. */
    private static final long FRESH_NS = 30_000_000_000L;
    private static final long TYPED_NS = 10 * 60_000_000_000L;
    private static final int STLS = 0x534c5453;
    private static final int CNXN = 0x4e584e43;

    private final AdbPorts announced;
    private final Supplier<List<InetAddress>> own;
    private final Diary diary;
    private final BooleanSupplier on;
    private final int first;
    private final int last;

    private InetSocketAddress adbd;
    private int typed = -1;
    private long typedAt;
    private boolean searched;
    private long searchedAt;
    /** The TLS servers of the last search made while no pairing was asked for, by port. */
    private Set<Integer> usual = Collections.emptySet();
    private TreeMap<Integer, InetAddress> tls = new TreeMap<>();

    /** With wireless debugging off, which `on` says, there is nothing to find and nothing is searched. */
    public PortFinder(AdbPorts announced, Supplier<List<InetAddress>> own, Diary diary, BooleanSupplier on) {
        this(announced, own, diary, on, FIRST, LAST);
    }

    PortFinder(AdbPorts announced, Supplier<List<InetAddress>> own, Diary diary, BooleanSupplier on,
            int first, int last) {
        this.announced = announced;
        this.own = own;
        this.diary = diary;
        this.on = on;
        this.first = first;
        this.last = last;
    }

    /** The port where adbd last answered, or -1. */
    public synchronized int known() {
        return adbd == null ? -1 : adbd.getPort();
    }

    /** The pairing port as a person read it from the phone's dialog: the first one tried. */
    synchronized void typed(int port) {
        typed = port;
        typedAt = System.nanoTime();
        diary.add("pairing port typed by hand: " + port);
    }

    /** Makes sure adbd's port is known and still adbd's, searching when it is not; says whether it is. */
    public synchronized boolean look() {
        searched = false; // asked for by a check or a switch that moved: what was seen before is old
        return connectPort() != null;
    }

    private synchronized InetSocketAddress connectPort() {
        if (!on.getAsBoolean()) {
            diary.add("wireless debugging is off");
            adbd = null;
            return null;
        }
        if (adbd != null) {
            if (ask(adbd) == Speaks.ADB) {
                return adbd;
            }
            diary.add("adbd left port " + adbd.getPort());
            adbd = null;
            searched = false;
        }
        for (InetAddress host : hosts()) {
            for (int port : announced.announced(AdbPorts.Kind.CONNECT)) {
                InetSocketAddress at = new InetSocketAddress(host, port);
                Speaks s = ask(at);
                diary.add("mDNS says adbd is at " + port + "; " + place(host) + ":" + port + " speaks " + s);
                if (s == Speaks.ADB) {
                    return adbd = at;
                }
            }
        }
        if (!searched || System.nanoTime() - searchedAt > FRESH_NS) {
            search();
            usual = new TreeSet<>(tls.keySet());
        }
        return adbd;
    }

    /** A connection to wireless debugging, or null. */
    Socket connect() {
        InetSocketAddress at = connectPort();
        if (at == null) {
            return null;
        }
        Socket s = new Socket();
        try {
            s.connect(at, ANSWER_MS);
            return s;
        } catch (IOException e) {
            diary.add("adbd answered on " + at.getPort() + " and then took no connection: " + e.getMessage());
            close(s);
            return null;
        }
    }

    /**
     * Joins a computer that opened with this TLS hello to the pairing service, or null. The service
     * lives only while the phone shows its code, on a new port each time, so it is looked for now.
     */
    synchronized Pairing pair(byte[] hello) {
        if (!on.getAsBoolean()) {
            diary.add("wireless debugging is off");
            return null;
        }
        Set<InetSocketAddress> tried = new LinkedHashSet<>();
        List<InetSocketAddress> told = new ArrayList<>();
        for (InetAddress host : hosts()) {
            if (typed > 0 && System.nanoTime() - typedAt < TYPED_NS) {
                told.add(new InetSocketAddress(host, typed));
            }
            for (int port : announced.announced(AdbPorts.Kind.PAIRING)) {
                told.add(new InetSocketAddress(host, port));
            }
        }
        Pairing p = offer(hello, told, tried);
        for (int round = 0; p == null && round < 2; round++) {
            search();
            List<InetSocketAddress> found = new ArrayList<>();
            // A server that was not there before the code appeared is the likely one.
            tls.forEach((port, host) -> found.add(usual.contains(port) ? found.size() : 0, new InetSocketAddress(host, port)));
            p = offer(hello, found, tried);
        }
        if (p == null) {
            diary.add("pairing: no server took the computer's hello; is the code on the screen?");
        }
        return p;
    }

    private Pairing offer(byte[] hello, List<InetSocketAddress> to, Set<InetSocketAddress> tried) {
        for (InetSocketAddress at : to) {
            if (!tried.add(at)) {
                continue;
            }
            Socket s = new Socket();
            try {
                s.connect(at, CONNECT_MS);
                s.getOutputStream().write(hello);
                s.setSoTimeout(2 * ANSWER_MS);
                byte[] buf = new byte[4096];
                int n = s.getInputStream().read(buf);
                if (n > 0 && buf[0] == 0x16) {
                    s.setSoTimeout(0);
                    diary.add("pairing: port " + at.getPort() + " took the computer's hello");
                    return new Pairing(s, java.util.Arrays.copyOf(buf, n));
                }
                diary.add("pairing: port " + at.getPort() + " did not (" + (n > 0 ? "byte " + buf[0] : "closed") + ")");
            } catch (IOException e) {
                diary.add("pairing: port " + at.getPort() + " did not: " + e.getMessage());
            }
            close(s);
        }
        return null;
    }

    /** Looks at every port of the phone, the likely ones first, and keeps what it recognises. */
    private void search() {
        TreeMap<Integer, InetAddress> servers = new TreeMap<>();
        for (InetAddress host : hosts()) {
            List<Integer> held = taken(first, last);
            int seen = held.size();
            searchPorts(host, held, servers);
            if (adbd == null && first == FIRST) {
                List<Integer> rest = taken(1_024, first - 1);
                rest.addAll(taken(last + 1, 65_535));
                seen += rest.size();
                searchPorts(host, rest, servers);
            }
            if (adbd == null && seen == 0) { // no port in use at all: this phone does not tell, so ask each
                searchPorts(host, range(first, last), servers);
            }
            if (adbd != null) {
                break; // both listen on every address: the others would show the same
            }
        }
        tls = servers;
        searched = true;
        searchedAt = System.nanoTime();
    }

    private static List<Integer> range(int from, int to) {
        List<Integer> r = new ArrayList<>();
        for (int p = from; p <= to; p++) {
            r.add(p);
        }
        return r;
    }

    /**
     * The ports somebody holds, told by trying to take each: a port in use refuses. Android passes
     * every connection through one of its daemons, about half a millisecond each and one at a time,
     * so connecting to thirty thousand ports takes longer than a pairing code lives; taking a port
     * asks nobody.
     */
    private List<Integer> taken(int from, int to) {
        long start = System.nanoTime();
        List<Integer> held = new ArrayList<>();
        TreeMap<String, Integer> errors = new TreeMap<>();
        each(range(from, to), p -> {
            try (Socket s = new Socket()) {
                s.setReuseAddress(true); // what is only winding down does not count
                s.bind(new InetSocketAddress(LOOPBACK, p));
            } catch (IOException e) {
                synchronized (held) {
                    held.add(p);
                    errors.merge(e.getClass().getSimpleName() + reason(e), 1, Integer::sum);
                }
            }
        });
        Collections.sort(held);
        diary.add("ports " + from + " to " + to + ": " + held.size() + " in use " + errors + ", in "
                + (System.nanoTime() - start) / 1_000_000 + " ms");
        return held;
    }

    private void searchPorts(InetAddress host, List<Integer> ports, TreeMap<Integer, InetAddress> servers) {
        if (ports.isEmpty()) {
            return;
        }
        long start = System.nanoTime();
        TreeMap<Integer, Speaks> open = new TreeMap<>();
        TreeMap<String, Integer> errors = new TreeMap<>();
        each(ports, port -> {
            Speaks s = ask(new InetSocketAddress(host, port), errors);
            if (s != Speaks.NOBODY) {
                synchronized (open) {
                    open.put(port, s);
                }
            }
        });
        StringBuilder others = new StringBuilder();
        open.forEach((port, s) -> {
            if (s == Speaks.ADB) {
                adbd = new InetSocketAddress(host, port);
            } else if (s == Speaks.TLS) {
                servers.put(port, host);
            }
            others.append(' ').append(port).append('=').append(s);
        });
        diary.add("asked " + ports.size() + " ports of " + place(host) + " from " + ports.get(0) + " in "
                + (System.nanoTime() - start) / 1_000_000 + " ms: open" + (open.isEmpty() ? " none" : others)
                + "; closed " + errors);
    }

    /** Does it for every port, several at a time, and returns when all are done. */
    private static void each(List<Integer> ports, IntConsumer what) {
        AtomicInteger next = new AtomicInteger();
        List<Thread> threads = new ArrayList<>();
        for (int i = 0; i < THREADS; i++) {
            Thread t = new Thread(() -> {
                for (int n = next.getAndIncrement(); n < ports.size(); n = next.getAndIncrement()) {
                    what.accept(ports.get(n));
                }
            }, "port-search");
            t.setDaemon(true);
            t.start();
            threads.add(t);
        }
        for (Thread t : threads) {
            joined(t);
        }
    }

    /** Waits for the thread whatever interrupts arrive, and leaves the interrupt for who waits next. */
    private static void joined(Thread t) {
        boolean interrupted = false;
        while (t.isAlive()) {
            try {
                t.join();
            } catch (InterruptedException e) {
                interrupted = true;
            }
        }
        if (interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    private Speaks ask(InetSocketAddress at) {
        return ask(at, new TreeMap<>());
    }

    /** Greets as adb does and says what the answer is. Nothing is authorised by it: adbd asks for TLS next. */
    private static Speaks ask(InetSocketAddress at, TreeMap<String, Integer> errors) {
        try (Socket s = new Socket()) {
            try {
                s.connect(at, CONNECT_MS);
            } catch (IOException e) {
                String why = e.getClass().getSimpleName() + reason(e);
                synchronized (errors) {
                    errors.merge(why, 1, Integer::sum);
                }
                return Speaks.NOBODY;
            }
            if (s.getLocalPort() == at.getPort() && s.getLocalAddress().equals(at.getAddress())) {
                return Speaks.NOBODY; // Linux gave our own end that very port, and we reached ourselves
            }
            try {
                s.setSoTimeout(ANSWER_MS);
                s.getOutputStream().write(greeting());
                byte[] head = new byte[4];
                InputStream in = s.getInputStream();
                int n = 0;
                for (int r = in.read(head, 0, 4); r > 0 && n + r <= 4; r = n < 4 ? in.read(head, n, 4 - n) : 0) {
                    n += r;
                }
                if (n == 4 && ByteBuffer.wrap(head).order(ByteOrder.LITTLE_ENDIAN).getInt() == STLS) {
                    return Speaks.ADB;
                }
                return n >= 2 && (head[0] == 0x15 || head[0] == 0x16) && head[1] == 3 ? Speaks.TLS : Speaks.OTHER;
            } catch (IOException e) {
                return Speaks.OTHER; // open, and silent or offended: not adbd, whose answer is prompt
            }
        } catch (IOException e) {
            return Speaks.OTHER; // it could only not be closed
        }
    }

    /** The error's own code (ECONNREFUSED, EPERM): the message around it carries the port. */
    private static String reason(IOException e) {
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("E[A-Z]{3,}").matcher(String.valueOf(e));
        return m.find() ? " " + m.group() : "";
    }

    static byte[] greeting() {
        byte[] banner = "host::".getBytes(StandardCharsets.US_ASCII);
        int sum = 0;
        for (byte b : banner) {
            sum += b & 0xff;
        }
        return ByteBuffer.allocate(24 + banner.length).order(ByteOrder.LITTLE_ENDIAN)
                .putInt(CNXN).putInt(0x01000001).putInt(256 * 1024).putInt(banner.length).putInt(sum)
                .putInt(~CNXN).put(banner).array();
    }

    private Collection<InetAddress> hosts() {
        Set<InetAddress> hosts = new LinkedHashSet<>();
        hosts.add(LOOPBACK);
        for (InetAddress a : own.get()) {
            if (a.getAddress().length == 4 && !a.isLoopbackAddress()) {
                hosts.add(a);
            }
        }
        return hosts;
    }

    private static final InetAddress LOOPBACK = loopback();

    private static InetAddress loopback() {
        try {
            return InetAddress.getByAddress(new byte[] {127, 0, 0, 1});
        } catch (java.net.UnknownHostException e) {
            throw new IllegalStateException(e); // four bytes are always an address
        }
    }

    private static String place(InetAddress a) {
        return a.isLoopbackAddress() ? "loopback" : "its own address";
    }

    private void close(Socket s) {
        try {
            s.close();
        } catch (IOException e) {
            diary.add("a socket did not close: " + e.getMessage());
        }
    }
}
