package io.nebulosa.adblazarus.tunnel;

import com.jcraft.jsch.JSch;
import com.jcraft.jsch.JSchException;
import com.jcraft.jsch.JSchHostKeyException;
import com.jcraft.jsch.Session;
import com.jcraft.jsch.SocketFactory;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.util.HashSet;
import java.util.Set;
import java.util.function.Supplier;

/**
 * Keeps one SSH session to the relay, with one reverse forward: the relay's loopback port leads
 * to this phone's adbd. It connects again whenever the session ends, until {@link #stop}.
 */
public final class Tunnel {
    public enum State { OFF, CONNECTING, CONNECTED, WAITING }

    /** Told after every change, on whichever thread made it. */
    public interface Listener {
        void changed();
    }

    public static final int KEEPALIVE_MS = 30_000;
    private static final int KEEPALIVE_MISSED = 3;
    private static final int CONNECT_MS = 20_000;
    private static final int MOST_CONNECTIONS = 16;
    /** How long the relay has to answer a check. */
    private static final int PROOF_MS = 15_000;
    private static final int LOOK_MS = 5_000;

    // What is offered to the relay, all of it in Android's own providers and in every OpenSSH since
    // 2013. app/full/keep.pro keeps the classes behind these names and drops the library's others.
    private static final String KEXES = "ecdh-sha2-nistp256,ecdh-sha2-nistp384,ecdh-sha2-nistp521,"
            + "diffie-hellman-group16-sha512,diffie-hellman-group14-sha256";
    private static final String CIPHERS = "aes128-gcm@openssh.com,aes256-gcm@openssh.com,aes128-ctr,aes256-ctr";
    private static final String MACS = "hmac-sha2-256-etm@openssh.com,hmac-sha2-512-etm@openssh.com,"
            + "hmac-sha2-256,hmac-sha2-512";

    private final TunnelSettings settings;
    private final PhoneIdentity identity;
    private final PortFinder finder;
    private final Diary diary;
    private final Supplier<String> about;
    private final Listener listener;
    private final int keepaliveMs;

    private Worker worker;
    private State state = State.OFF;
    private String lastError = "";
    private int connections;
    private boolean traffic;
    private long trafficToldAt;

    /** What `about` says opens the diagnosis a computer can ask for through the tunnel. */
    public Tunnel(TunnelSettings settings, PhoneIdentity identity, PortFinder finder, Diary diary,
            Supplier<String> about, Listener listener) {
        this(settings, identity, finder, diary, about, listener, KEEPALIVE_MS);
    }

    Tunnel(TunnelSettings settings, PhoneIdentity identity, PortFinder finder, Diary diary,
            Supplier<String> about, Listener listener, int keepaliveMs) {
        this.settings = settings;
        this.identity = identity;
        this.finder = finder;
        this.diary = diary;
        this.about = about;
        this.listener = listener;
        this.keepaliveMs = keepaliveMs;
    }

    public synchronized State state() {
        return state;
    }

    /** Why the last attempt, session or connection failed; empty when nothing has. */
    public synchronized String lastError() {
        return lastError;
    }

    /** How many adb connections are open through the tunnel now. */
    public synchronized int connections() {
        return connections;
    }

    /** Whether an adb connection moved data since the last time this was asked. */
    public synchronized boolean takeTraffic() {
        boolean was = traffic;
        traffic = false;
        return was;
    }

    /** Whether it is connecting, or waiting for the relay to answer a check. */
    public boolean working() {
        Worker w;
        synchronized (this) {
            if (state == State.CONNECTING) {
                return true;
            }
            w = worker;
        }
        return w != null && w.proving();
    }

    /**
     * Connected: the relay must answer now, or the session is given up and made again. Waiting: the
     * next attempt is made now, unless the relay had refused this phone.
     */
    public void check() {
        Worker w;
        synchronized (this) {
            w = worker;
        }
        if (w != null) {
            w.check();
        }
    }

    public synchronized void start() {
        if (worker == null) {
            worker = new Worker();
            Thread t = new Thread(worker, "tunnel");
            t.setDaemon(true);
            t.start();
        }
    }

    /** Off, at once: the relay's session and every adb connection are cut before this returns. */
    public void stop() {
        Worker w;
        synchronized (this) {
            w = worker;
            worker = null;
            state = State.OFF;
            connections = 0;
        }
        if (w != null) {
            w.end();
        }
        listener.changed();
    }

    /** The phone moved to another network: the old session is dead even if nothing says so yet. */
    public void networkChanged() {
        Worker w;
        synchronized (this) {
            w = worker;
        }
        if (w != null) {
            w.reconnect();
        }
    }

    /** One started tunnel. A stopped one can no longer touch the state of the next. */
    final class Worker implements Runnable {
        private final Backoff backoff = new Backoff();
        private final Set<Socket> adbSockets = new HashSet<>();
        private Socket relay;
        private boolean ended;
        private boolean hurry;
        private boolean refused;
        private boolean checkAsked;
        private boolean proving;
        private long heard;
        /** What the relay of this session sends; one of a session before may still be ending. */
        private Heard stream;

        @Override
        public void run() {
            while (!isEnded()) {
                Backoff.Failure why = Backoff.Failure.NETWORK;
                report(State.CONNECTING, null);
                try {
                    report(State.WAITING, session());
                } catch (JSchHostKeyException e) {
                    why = Backoff.Failure.REFUSED;
                    report(State.WAITING, "the relay's host key is NOT the pinned one: not connected");
                } catch (JSchException e) {
                    String said = String.valueOf(e.getMessage());
                    if (said.startsWith("Auth fail")) {
                        why = Backoff.Failure.REFUSED;
                        said = "the relay does not take this phone's key";
                    } else if (said.startsWith("remote port forwarding failed")) {
                        said = "the relay did not give port " + settings.listenPort
                                + ": not allowed, or still held by the session before";
                    }
                    report(State.WAITING, said);
                } catch (RuntimeException e) {
                    // The library or the key store failed in a way neither declares. This thread
                    // must outlive it: the next attempt may find it gone (a key store still starting).
                    report(State.WAITING, "the attempt failed: " + e);
                }
                pause(why, backoff.next(why));
            }
        }

        /** Connects, forwards, and returns why the session is over. */
        private String session() throws JSchException {
            JSch ssh = new JSch();
            ssh.setHostKeyRepository(settings.pin);
            ssh.addIdentity(identity, null);
            Session s = ssh.getSession(settings.user, settings.host, settings.port);
            s.setConfig("StrictHostKeyChecking", "yes");
            s.setConfig("server_host_key", settings.pin.algorithms());
            s.setConfig("PreferredAuthentications", "publickey");
            s.setConfig("PubkeyAcceptedAlgorithms", PhoneIdentity.TYPE);
            s.setConfig("enable_auth_none", "no");
            s.setConfig("kex", KEXES);
            s.setConfig("CheckKexes", KEXES);
            s.setConfig("CheckSignatures", settings.pin.algorithms());
            s.setConfig("CheckCiphers", CIPHERS);
            s.setConfig("cipher.c2s", CIPHERS);
            s.setConfig("cipher.s2c", CIPHERS);
            s.setConfig("mac.c2s", MACS);
            s.setConfig("mac.s2c", MACS);
            s.setSocketFactory(new RelaySocket());
            s.setServerAliveInterval(keepaliveMs);
            s.setServerAliveCountMax(KEEPALIVE_MISSED);
            s.setDaemonThread(true);
            try {
                s.connect(CONNECT_MS);
                s.setPortForwardingR("127.0.0.1", settings.listenPort, AdbChannel.class.getName(),
                        new Object[] {this});
                report(State.CONNECTED, "");
                long up = System.nanoTime();
                String over = "the session with the relay ended";
                while (s.isConnected() && !isOver() && !isEnded()) {
                    if (takeCheck() && !relayAnswers(s)) {
                        over = "the relay did not answer a check: connecting again";
                        break;
                    }
                    napInSession();
                }
                backoff.sessionLasted((System.nanoTime() - up) / 1_000_000);
                return over;
            } finally {
                s.disconnect();
                cutConnections();
            }
        }

        /** Asks the relay for an answer, and says whether anything came from it before the time was up. */
        private boolean relayAnswers(Session s) {
            long before;
            synchronized (this) {
                before = heard;
            }
            try {
                s.sendKeepAliveMsg();
            } catch (Exception e) { // what the library declares: the session broke while writing
                note("the relay could not be asked: " + e.getMessage());
                return false;
            }
            long until = System.nanoTime() + PROOF_MS * 1_000_000L;
            synchronized (this) {
                while (heard == before && s.isConnected() && !isOver() && !ended) {
                    long left = (until - System.nanoTime()) / 1_000_000;
                    if (left <= 0) {
                        return false;
                    }
                    nap(left);
                }
                proving = false;
            }
            listener.changed();
            return true;
        }

        private synchronized void cameSomething() {
            heard++;
            if (proving) {
                notifyAll();
            }
        }

        /**
         * The relay's stream ended. The library says so a moment later than this, and whoever looked in between
         * would wait for the next look, in which the phone may be suspended with the loss unseen.
         */
        private synchronized void over(Heard which) {
            which.over = true;
            notifyAll();
        }

        private synchronized boolean isOver() {
            return stream.over;
        }

        private synchronized void napInSession() {
            if (!isOver() && !checkAsked) { // either may have come since the loop looked
                nap(LOOK_MS);
            }
        }

        private synchronized boolean takeCheck() {
            boolean was = checkAsked;
            checkAsked = false;
            return was;
        }

        synchronized boolean proving() {
            return proving;
        }

        synchronized void check() {
            if (proving) {
                // The check before this one never ended: its question is stuck in a socket nobody reads.
                reconnect();
            } else if (stateNow() == State.CONNECTED) {
                checkAsked = true;
                proving = true;
                notifyAll();
            } else if (stateNow() == State.WAITING && !refused) {
                hurry = true;
                notifyAll();
            }
        }

        private State stateNow() {
            synchronized (Tunnel.this) {
                return worker == this ? state : State.OFF;
            }
        }

        private void report(State now, String error) {
            synchronized (this) {
                checkAsked = false;
                proving = false;
            }
            synchronized (Tunnel.this) {
                if (worker != this) {
                    return;
                }
                state = now;
                if (error != null) {
                    lastError = error;
                }
            }
            listener.changed();
        }

        private synchronized boolean isEnded() {
            return ended;
        }

        /** May return early; both callers look again at what they wait for. */
        private synchronized void nap(long ms) {
            if (!ended) {
                try {
                    wait(ms);
                } catch (InterruptedException e) {
                    // Only end() ends this thread. The library interrupts it when the relay answers
                    // the forward request, and that may land here, after the answer was read.
                    return;
                }
            }
        }

        private synchronized void pause(Backoff.Failure why, long ms) {
            refused = why == Backoff.Failure.REFUSED;
            long until = System.nanoTime() + ms * 1_000_000;
            long left = ms;
            while (!ended && !hurry && left > 0) {
                nap(left);
                left = (until - System.nanoTime()) / 1_000_000;
            }
            hurry = false;
            refused = false;
        }

        synchronized void reconnect() {
            hurry = true;
            backoff.reset();
            close(relay);
            notifyAll();
        }

        void end() {
            synchronized (this) {
                ended = true;
                close(relay);
                notifyAll();
            }
            cutConnections();
        }

        private void cutConnections() {
            synchronized (this) {
                for (Socket s : adbSockets) {
                    close(s);
                }
            }
        }

        /** A computer asked how things are, instead of asking for adb. */
        String diagnosis() {
            return about.get() + "\n" + diary.text();
        }

        /** A computer says which port the phone's dialog shows, as a person there read it. */
        String typed(String port) {
            if (!port.matches("[0-9]{4,5}") || Integer.parseInt(port) > 65535) {
                return "that is not a port";
            }
            finder.typed(Integer.parseInt(port));
            return "it will be tried first";
        }

        /**
         * A connection that opened with this byte arrived from the relay: joins it to wireless
         * debugging. Null when it cannot be, with the reason in {@link #lastError}.
         */
        Socket openAdbd(byte first) {
            if (AdbPorts.kindOf(first) != AdbPorts.Kind.CONNECT) {
                note("a connection that is not adb's was closed");
                return null;
            }
            if (full()) {
                return null;
            }
            Socket s = finder.connect();
            if (s == null) {
                note("asked to connect, but no port of this phone answers as adbd");
            }
            return keep(s);
        }

        /** The same for a pairing, whose service is asked with the computer's own first message. */
        PortFinder.Pairing openPairing(byte[] hello) {
            if (full()) {
                return null;
            }
            PortFinder.Pairing p = finder.pair(hello);
            if (p == null) {
                note("asked to pair, but no port of this phone takes a pairing: is the code on the screen?");
            }
            return p == null || keep(p.socket) == null ? null : p;
        }

        private synchronized boolean full() {
            return ended || adbSockets.size() >= MOST_CONNECTIONS;
        }

        private Socket keep(Socket s) {
            if (s == null) {
                return null;
            }
            synchronized (this) {
                if (!ended) {
                    adbSockets.add(s);
                }
            }
            if (isEnded()) {
                close(s);
                return null;
            }
            try {
                s.setTcpNoDelay(true);
            } catch (IOException e) {
                note("adbd closed at once: " + e.getMessage());
                closeAdbd(s);
                return null;
            }
            count();
            return s;
        }

        /** Bytes went through an adb connection. Told at most every ten seconds. */
        void moved() {
            long now = System.nanoTime();
            synchronized (Tunnel.this) {
                if (worker != this || now - trafficToldAt < 10_000_000_000L && trafficToldAt != 0) {
                    return;
                }
                trafficToldAt = now;
                traffic = true;
            }
            listener.changed();
        }

        void closeAdbd(Socket s) {
            synchronized (this) {
                adbSockets.remove(s);
            }
            close(s);
            count();
        }

        void note(String error) {
            synchronized (Tunnel.this) {
                if (worker != this) {
                    return;
                }
                lastError = error;
            }
            diary.add(error);
            listener.changed();
        }

        private void count() {
            int open;
            synchronized (this) {
                open = adbSockets.size();
            }
            synchronized (Tunnel.this) {
                if (worker != this) {
                    return;
                }
                connections = open;
            }
            listener.changed();
        }

        private void close(Socket s) {
            if (s != null) {
                try {
                    s.close();
                } catch (IOException e) {
                    note("a socket did not close: " + e.getMessage());
                }
            }
        }

        /** Holds the socket to the relay from its first moment, so stop() can cut any stage. */
        private final class RelaySocket implements SocketFactory {
            @Override
            public Socket createSocket(String host, int port) throws IOException {
                InetSocketAddress at = new InetSocketAddress(host, port);
                if (at.isUnresolved()) {
                    throw new IOException("no address found for the relay");
                }
                Socket s = new Socket();
                synchronized (Worker.this) {
                    if (ended) {
                        throw new IOException("the tunnel was switched off");
                    }
                    relay = s;
                    hurry = false;
                }
                s.connect(at, CONNECT_MS);
                s.setTcpNoDelay(true);
                return s;
            }

            @Override
            public InputStream getInputStream(Socket s) throws IOException {
                Heard h = new Heard(s.getInputStream());
                synchronized (Worker.this) {
                    stream = h;
                }
                return h;
            }

            @Override
            public OutputStream getOutputStream(Socket s) throws IOException {
                return s.getOutputStream();
            }
        }

        /** What the relay sends, noted as it arrives, and its end noticed at once. */
        private final class Heard extends FilterInputStream {
            private boolean over; // guarded by the worker

            Heard(InputStream in) {
                super(in);
            }

            @Override
            public int read() throws IOException {
                byte[] one = new byte[1];
                return read(one, 0, 1) < 0 ? -1 : one[0] & 0xff;
            }

            @Override
            public int read(byte[] to, int at, int most) throws IOException {
                boolean end = true;
                try {
                    int n = super.read(to, at, most);
                    end = n < 0;
                    if (n > 0) {
                        cameSomething();
                    }
                    return n;
                } catch (SocketTimeoutException e) {
                    end = false; // nothing came for a while: the library's own keepalive runs on this
                    throw e;
                } finally {
                    if (end) {
                        over(this);
                    }
                }
            }
        }
    }
}
