package io.nebulosa.adblazarus.tunnel;

import com.jcraft.jsch.ChannelForwardedTCPIP;
import com.jcraft.jsch.ForwardedTCPIPDaemon;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.concurrent.locks.LockSupport;

/** One connection that came through the relay, joined to adbd. The library creates it by name. */
public final class AdbChannel implements ForwardedTCPIPDaemon {
    private static final long FIRST_BYTE_MS = 15_000L;
    /**
     * A connection that opens with this byte is told how the phone is and what was tried to find adbd.
     * It works with no adbd to talk to, which is when someone needs to know what is wrong.
     */
    private static final byte DIAGNOSE = '?';
    /** And with this one, which port the phone's pairing dialog shows: tried first, believed no more than any. */
    private static final byte PAIRING_PORT = '!';
    private static final long LAST_BYTES_MS = 5_000L;

    private ChannelForwardedTCPIP channel;
    private InputStream fromComputer;
    private OutputStream toComputer;
    private Tunnel.Worker tunnel;

    @Override
    public void setChannel(ChannelForwardedTCPIP channel, InputStream in, OutputStream out) {
        this.channel = channel;
        this.fromComputer = in;
        this.toComputer = out;
    }

    @Override
    public void setArg(Object[] arg) {
        tunnel = (Tunnel.Worker) arg[0];
    }

    @Override
    public void run() {
        try {
            byte[] head = new byte[1];
            if (!firstByteCame() || fromComputer.read(head) != 1) {
                return;
            }
            if (head[0] == DIAGNOSE) {
                answer(tunnel.diagnosis());
                return;
            }
            if (head[0] == PAIRING_PORT) {
                answer(tunnel.typed(line()));
                return;
            }
            byte[] opening = head;
            byte[] answered = {};
            Socket adbd;
            if (AdbPorts.kindOf(head[0]) == AdbPorts.Kind.PAIRING) {
                opening = tlsRecord(head[0]);
                PortFinder.Pairing p = tunnel.openPairing(opening);
                adbd = p == null ? null : p.socket;
                answered = p == null ? answered : p.answered;
                opening = new byte[0]; // it has it already
            } else {
                adbd = tunnel.openAdbd(head[0]);
            }
            if (adbd == null) {
                return;
            }
            try {
                toComputer.write(answered);
                toComputer.flush();
                Thread back = new Thread(() -> copyBack(adbd), "tunnel-back");
                back.setDaemon(true);
                back.start();
                OutputStream toAdbd = adbd.getOutputStream();
                toAdbd.write(opening);
                copy(fromComputer, toAdbd);
            } finally {
                tunnel.closeAdbd(adbd);
            }
        } catch (IOException e) {
            tunnel.note("an adb connection ended: " + e.getMessage());
        } finally {
            channel.disconnect();
        }
    }

    private void answer(String text) throws IOException {
        toComputer.write((text + "\n").getBytes(StandardCharsets.UTF_8));
        finish();
    }

    /**
     * Ends what goes to the computer and waits until it has taken it. The library sends it from a
     * thread of its own, and closing the channel at once would drop what is still on its way.
     */
    private void finish() throws IOException {
        toComputer.close();
        long until = System.nanoTime() + LAST_BYTES_MS * 1_000_000;
        while (!channel.isEOF() && !channel.isClosed() && channel.isConnected() && System.nanoTime() < until) {
            LockSupport.parkNanos(10_000_000L);
        }
    }

    /** The rest of a short line, to its end. */
    private String line() throws IOException {
        StringBuilder s = new StringBuilder();
        for (int c = next(); c != '\n' && s.length() < 32; c = next()) {
            s.append((char) c);
        }
        return s.toString();
    }

    /** The computer's whole first TLS record, which is offered to more than one port. */
    private byte[] tlsRecord(byte first) throws IOException {
        byte[] head = {first, (byte) next(), (byte) next(), (byte) next(), (byte) next()};
        int length = (head[3] & 0xff) << 8 | head[4] & 0xff;
        byte[] record = Arrays.copyOf(head, 5 + length);
        for (int i = 5; i < record.length; i++) {
            record[i] = (byte) next();
        }
        return record;
    }

    private int next() throws IOException {
        int c = firstByteCame() ? fromComputer.read() : -1;
        if (c < 0) {
            throw new IOException("the computer stopped in the middle of its first message");
        }
        return c;
    }

    private void copyBack(Socket adbd) {
        try {
            copy(adbd.getInputStream(), toComputer);
            finish();
        } catch (IOException e) {
            if (!adbd.isClosed()) { // closed here means the other direction ended first
                tunnel.note("an adb connection ended: " + e.getMessage());
            }
        } finally {
            tunnel.closeAdbd(adbd);
            channel.disconnect();
        }
    }

    /** A connection that says nothing is dropped, not kept: a pipe's read has no time limit. */
    private boolean firstByteCame() throws IOException {
        long until = System.nanoTime() + FIRST_BYTE_MS * 1_000_000;
        while (fromComputer.available() == 0) {
            if (System.nanoTime() > until || channel.isClosed() || !channel.isConnected()) {
                return false;
            }
            LockSupport.parkNanos(10_000_000L); // may return early, which only means looking sooner
        }
        return true;
    }

    private void copy(InputStream in, OutputStream out) throws IOException {
        byte[] buf = new byte[16 * 1024];
        for (int n = in.read(buf); n >= 0; n = in.read(buf)) {
            out.write(buf, 0, n);
            tunnel.moved();
            out.flush(); // a pipe's reader sleeps up to a second unless it is told
        }
    }
}
