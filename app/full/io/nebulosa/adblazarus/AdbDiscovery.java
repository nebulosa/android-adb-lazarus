package io.nebulosa.adblazarus;

import android.content.Context;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.util.Log;

import io.nebulosa.adblazarus.tunnel.AdbPorts;
import io.nebulosa.adblazarus.tunnel.Diary;

import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.SocketException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executor;

/**
 * Listens to mDNS for the ports of this phone's adbd, and keeps listening to each service it finds,
 * so a port that changes is followed. Everything runs on the main thread.
 */
final class AdbDiscovery {
    private final NsdManager nsd;
    private final Executor main;
    private final AdbPorts ports;
    private final Diary diary;
    private final Runnable changed;
    private final List<Search> searches = new ArrayList<>();

    AdbDiscovery(Context c, AdbPorts ports, Diary diary, Runnable changed) {
        this.nsd = c.getSystemService(NsdManager.class);
        this.main = c.getMainExecutor();
        this.ports = ports;
        this.diary = diary;
        this.changed = changed;
    }

    /** Forgets what it knew and asks again: a new network, or a switch that moved. */
    void restart() {
        stop();
        for (AdbPorts.Kind kind : AdbPorts.Kind.values()) {
            Search s = new Search(kind);
            searches.add(s);
            nsd.discoverServices(kind.service, NsdManager.PROTOCOL_DNS_SD, s);
        }
    }

    void stop() {
        for (Search s : searches) {
            s.end();
        }
        searches.clear();
        ports.clear();
        changed.run();
    }

    static List<InetAddress> own() {
        List<InetAddress> own = new ArrayList<>();
        try {
            for (NetworkInterface n : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                own.addAll(Collections.list(n.getInetAddresses()));
            }
        } catch (SocketException e) {
            Log.w(Enabler.TAG, "the phone's own addresses could not be read", e);
        }
        return own;
    }

    /** One search for one of the two services. Android calls it back on the main thread. */
    private final class Search implements NsdManager.DiscoveryListener {
        private final AdbPorts.Kind kind;
        private final Map<String, Follow> followed = new HashMap<>();
        private boolean started;
        private boolean ended;

        Search(AdbPorts.Kind kind) {
            this.kind = kind;
        }

        void end() {
            ended = true;
            for (Follow f : followed.values()) {
                f.end();
            }
            followed.clear();
            if (started) {
                nsd.stopServiceDiscovery(this);
            } // else onDiscoveryStarted stops it: Android refuses to stop one that has not started
        }

        @Override
        public void onDiscoveryStarted(String type) {
            started = true;
            diary.add("mDNS " + kind + ": searching");
            if (ended) {
                nsd.stopServiceDiscovery(this);
            }
        }

        @Override
        public void onServiceFound(NsdServiceInfo info) {
            String name = info.getServiceName();
            diary.add("mDNS " + kind + ": a service is there");
            if (!ended && !followed.containsKey(name)) {
                Follow f = new Follow(kind, name);
                followed.put(name, f);
                nsd.registerServiceInfoCallback(info, main, f);
            }
        }

        @Override
        public void onServiceLost(NsdServiceInfo info) {
            diary.add("mDNS " + kind + ": a service went");
            Follow f = followed.remove(info.getServiceName());
            if (f != null) {
                f.end();
                f.onServiceLost();
            }
        }

        @Override
        public void onStartDiscoveryFailed(String type, int code) {
            diary.add("mDNS " + kind + ": the search did not start, error " + code);
            Log.w(Enabler.TAG, "mDNS search for " + type + " did not start: " + code);
        }

        @Override
        public void onStopDiscoveryFailed(String type, int code) {
            Log.w(Enabler.TAG, "mDNS search for " + type + " did not stop: " + code);
        }

        @Override
        public void onDiscoveryStopped(String type) {}
    }

    /** One announced service: its address and port, now and whenever they change. */
    private final class Follow implements NsdManager.ServiceInfoCallback {
        private final AdbPorts.Kind kind;
        private final String name;
        private boolean ended;
        private boolean failed;

        Follow(AdbPorts.Kind kind, String name) {
            this.kind = kind;
            this.name = name;
        }

        void end() {
            ended = true;
            if (!failed) {
                nsd.unregisterServiceInfoCallback(this);
            }
        }

        @Override
        public void onServiceUpdated(NsdServiceInfo info) {
            if (!ended) {
                List<InetAddress> own = own();
                long mine = info.getHostAddresses().stream()
                        .filter(a -> own.stream().anyMatch(b -> Arrays.equals(a.getAddress(), b.getAddress()))).count();
                diary.add("mDNS " + kind + ": port " + info.getPort() + ", " + info.getHostAddresses().size()
                        + " addresses, " + mine + " of them this phone's");
                ports.found(kind, name, info.getPort(), info.getHostAddresses(), own);
                changed.run();
            }
        }

        @Override
        public void onServiceLost() {
            ports.lost(kind, name);
            changed.run();
        }

        @Override
        public void onServiceInfoCallbackRegistrationFailed(int code) {
            failed = true;
            diary.add("mDNS " + kind + ": would not follow the service, error " + code);
            Log.w(Enabler.TAG, "mDNS would not follow " + name + ": " + code);
        }

        @Override
        public void onServiceInfoCallbackUnregistered() {}
    }
}
