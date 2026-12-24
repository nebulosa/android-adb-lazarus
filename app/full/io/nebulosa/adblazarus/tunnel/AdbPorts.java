package io.nebulosa.adblazarus.tunnel;

import java.net.InetAddress;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The two random ports of this phone's adbd, as mDNS announces them. Other devices on the same
 * wifi announce theirs too, so a service counts only when its address is one of the phone's own.
 */
public final class AdbPorts {
    public enum Kind {
        /** Wireless debugging itself: announced while it is switched on. */
        CONNECT("_adb-tls-connect._tcp"),
        /** Announced only while the phone shows a pairing code. */
        PAIRING("_adb-tls-pairing._tcp");

        public final String service;

        Kind(String service) {
            this.service = service;
        }
    }

    private final Map<Kind, Map<String, Integer>> ports = new EnumMap<>(Kind.class);
    /** Every port announced, whoever by: {@link PortFinder} asks the phone itself whether it is its own. */
    private final Map<Kind, Map<String, Integer>> all = new EnumMap<>(Kind.class);

    public AdbPorts() {
        for (Kind k : Kind.values()) {
            ports.put(k, new LinkedHashMap<>());
            all.put(k, new LinkedHashMap<>());
        }
    }

    public synchronized void found(Kind kind, String name, int port,
            Collection<InetAddress> hosts, Collection<InetAddress> own) {
        Map<String, Integer> known = ports.get(kind);
        known.remove(name); // the last one announced goes last
        all.get(kind).remove(name);
        if (port > 0) {
            all.get(kind).put(name, port);
        }
        if (port > 0 && shareOne(hosts, own)) {
            known.put(name, port);
        }
    }

    public synchronized void lost(Kind kind, String name) {
        ports.get(kind).remove(name);
        all.get(kind).remove(name);
    }

    /** Every port announced for this service, the phone's own first and each once. */
    synchronized List<Integer> announced(Kind kind) {
        Set<Integer> list = new LinkedHashSet<>(ports.get(kind).values());
        list.addAll(all.get(kind).values());
        return new ArrayList<>(list);
    }

    public synchronized void clear() {
        for (Map<String, Integer> known : ports.values()) {
            known.clear();
        }
        for (Map<String, Integer> known : all.values()) {
            known.clear();
        }
    }

    /** The port announced last, or -1. */
    public synchronized int port(Kind kind) {
        int last = -1;
        for (int p : ports.get(kind).values()) {
            last = p;
        }
        return last;
    }

    /**
     * Which port a connection is for, by its first byte. The computer speaks first in both
     * protocols: pairing opens with a TLS record, a connection with adb's own CNXN message.
     * Anything else is neither, and null.
     */
    static Kind kindOf(byte first) {
        switch (first) {
            case 0x16:
                return Kind.PAIRING;
            case 'C':
                return Kind.CONNECT;
            default:
                return null;
        }
    }

    private static boolean shareOne(Collection<InetAddress> a, Collection<InetAddress> b) {
        for (InetAddress x : a) {
            for (InetAddress y : b) {
                // by their bytes: an IPv6 address also carries the interface it was seen on
                if (Arrays.equals(x.getAddress(), y.getAddress())) {
                    return true;
                }
            }
        }
        return false;
    }
}
