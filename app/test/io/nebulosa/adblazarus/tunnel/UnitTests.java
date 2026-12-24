package io.nebulosa.adblazarus.tunnel;

import com.jcraft.jsch.HostKeyRepository;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PublicKey;
import java.security.Signature;
import java.security.interfaces.ECPublicKey;
import java.security.spec.ECGenParameterSpec;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;

/** Unit tests of the tunnel's own code: no phone, no network, no test library. */
public final class UnitTests {
    public static void main(String[] args) throws Exception {
        long start = System.nanoTime();
        int run = 0;
        int failed = 0;
        for (Method m : UnitTests.class.getDeclaredMethods()) {
            if (!m.getName().startsWith("test")) {
                continue;
            }
            run++;
            try {
                m.invoke(new UnitTests());
                System.out.println("ok   " + m.getName());
            } catch (InvocationTargetException e) {
                failed++;
                System.out.println("FAIL " + m.getName());
                e.getCause().printStackTrace(System.out);
            }
        }
        System.out.println(run + " unit tests, " + failed + " failed, "
                + (System.nanoTime() - start) / 1_000_000 + " ms");
        System.exit(failed == 0 && run > 0 ? 0 : 1);
    }

    // ---- settings

    void testSettingsAreReadFromALink() throws Exception {
        String key = hostKey();
        TunnelSettings s = TunnelSettings.parse(link("relay.example", "2222", "adbrelay", "4040", key));
        equal("relay.example", s.host);
        equal(2222, s.port);
        equal("adbrelay", s.user);
        equal(4040, s.listenPort);
        equal("ecdsa-sha2-nistp256", s.pin.type());
    }

    void testSettingsSurviveARoundTrip() throws Exception {
        String link = link("192.0.2.7", "22", "adbrelay", "4040", hostKey());
        equal(link, TunnelSettings.parse(link).toLink());
    }

    void testPortDefaultsTo22() throws Exception {
        String link = "adblazarus://tunnel?host=relay.example&user=u&listen=4040&hostkey=" + hostKey();
        equal(22, TunnelSettings.parse(link).port);
    }

    void testAPastedLinkMayBeWrappedAndPadded() throws Exception {
        String link = link("relay.example", "22", "adbrelay", "4040", hostKey());
        String wrapped = "  " + link.substring(0, 40) + "\n" + link.substring(40, 90) + " \r\n"
                + link.substring(90) + "\n";
        equal(link, TunnelSettings.parse(wrapped).toLink());
    }

    void testStandardBase64HostKeysAreReadToo() throws Exception {
        KeyPair pair = keyPair("secp256r1");
        String standard = Base64.getEncoder().encodeToString(blob(pair));
        TunnelSettings s = TunnelSettings.parse(link("relay.example", "22", "u", "4040", standard));
        equal(HostKeyRepository.OK, s.pin.check("relay.example", blob(pair)));
    }

    void testBadSettingsAreRefusedByName() throws Exception {
        String k = hostKey();
        refused("empty", "");
        refused("adblazarus://tunnel", "https://relay.example/?host=a");
        refused("host", link("", "22", "u", "4040", k));
        refused("host", link("-oProxyCommand=x", "22", "u", "4040", k));
        refused("host", link("a/b", "22", "u", "4040", k));
        refused("port", link("h", "0", "u", "4040", k));
        refused("port", link("h", "65536", "u", "4040", k));
        refused("port", link("h", "22x", "u", "4040", k));
        refused("user", link("h", "22", "Root;x", "4040", k));
        refused("listen", link("h", "22", "u", "80", k));
        refused("listen", link("h", "22", "u", "70000", k));
        refused("hostkey", link("h", "22", "u", "4040", ""));
        refused("hostkey", link("h", "22", "u", "4040", "not*base64"));
        refused("hostkey", link("h", "22", "u", "4040", k.substring(0, k.length() - 8)));
        refused("hostkey", "adblazarus://tunnel?host=h&user=u&listen=4040");
        refused("twice", link("h", "22", "u", "4040", k) + "&host=other");
        refused("unknown", link("h", "22", "u", "4040", k) + "&hostkeycheck=no");
    }

    void testAnEd25519HostKeyIsRefusedNamingWhatWorks() throws Exception {
        byte[] ed = ssh("ssh-ed25519".getBytes(StandardCharsets.US_ASCII), new byte[32]);
        refused("ecdsa-sha2-nistp256", link("h", "22", "u", "4040", url(ed)));
    }

    // ---- host key pinning

    void testOnlyThePinnedKeyPasses() throws Exception {
        KeyPair right = keyPair("secp256r1");
        HostKeyPin pin = HostKeyPin.parse(url(blob(right)));
        equal(HostKeyRepository.OK, pin.check("any.name", blob(right)));
        equal(HostKeyRepository.CHANGED, pin.check("any.name", blob(keyPair("secp256r1"))));
        equal(HostKeyRepository.CHANGED, pin.check("any.name", new byte[0]));
        equal(HostKeyRepository.CHANGED, pin.check("any.name", null));
    }

    void testAKeyCannotBeAddedOrRemoved() throws Exception {
        KeyPair right = keyPair("secp256r1");
        HostKeyPin pin = HostKeyPin.parse(url(blob(right)));
        try {
            pin.add(null, null);
            throw new AssertionError("a host key was accepted");
        } catch (UnsupportedOperationException expected) {
            equal(HostKeyRepository.OK, pin.check("h", blob(right)));
        }
        try {
            pin.remove("h", null);
            throw new AssertionError("the pin was removed");
        } catch (UnsupportedOperationException expected) {
            equal(HostKeyRepository.OK, pin.check("h", blob(right)));
        }
    }

    void testThePinLimitsTheAlgorithmsAsked() throws Exception {
        equal("ecdsa-sha2-nistp256", HostKeyPin.parse(hostKey()).algorithms());
        KeyPairGenerator g = KeyPairGenerator.getInstance("RSA");
        g.initialize(2048);
        java.security.interfaces.RSAPublicKey rsa =
                (java.security.interfaces.RSAPublicKey) g.generateKeyPair().getPublic();
        byte[] blob = ssh("ssh-rsa".getBytes(StandardCharsets.US_ASCII),
                rsa.getPublicExponent().toByteArray(), rsa.getModulus().toByteArray());
        equal("rsa-sha2-512,rsa-sha2-256", HostKeyPin.parse(url(blob)).algorithms());
    }

    // ---- the phone's key

    void testThePublicKeyLineIsWhatOpenSshReads() throws Exception {
        KeyPair pair = keyPair("secp256r1");
        String[] line = new PhoneIdentity(pair.getPrivate(), pair.getPublic()).publicLine("phone").split(" ");
        equal(3, line.length);
        equal("ecdsa-sha2-nistp256", line[0]);
        equal("phone", line[2]);
        ByteBuffer b = ByteBuffer.wrap(Base64.getDecoder().decode(line[1]));
        equal("ecdsa-sha2-nistp256", new String(field(b), StandardCharsets.US_ASCII));
        equal("nistp256", new String(field(b), StandardCharsets.US_ASCII));
        byte[] point = field(b);
        equal(65, point.length);
        equal(4, (int) point[0]);
        equal(((ECPublicKey) pair.getPublic()).getW().getAffineX(),
                new java.math.BigInteger(1, Arrays.copyOfRange(point, 1, 33)));
        equal(0, b.remaining());
    }

    void testSignaturesAreInSshFormAndVerify() throws Exception {
        KeyPair pair = keyPair("secp256r1");
        PhoneIdentity id = new PhoneIdentity(pair.getPrivate(), pair.getPublic());
        byte[] data = "what the relay asks to be signed".getBytes(StandardCharsets.US_ASCII);
        // r and s change length with their leading zeros: enough rounds to meet the short ones.
        for (int i = 0; i < 600; i++) {
            ByteBuffer outer = ByteBuffer.wrap(id.getSignature(data, "ecdsa-sha2-nistp256"));
            equal("ecdsa-sha2-nistp256", new String(field(outer), StandardCharsets.US_ASCII));
            ByteBuffer rs = ByteBuffer.wrap(field(outer));
            byte[] r = field(rs);
            byte[] s = field(rs);
            equal(0, rs.remaining());
            Signature v = Signature.getInstance("SHA256withECDSA");
            v.initVerify(pair.getPublic());
            v.update(data);
            equal(true, v.verify(der(r, s)));
        }
    }

    void testOnlyAP256KeyIsTaken() throws Exception {
        KeyPair pair = keyPair("secp384r1");
        try {
            new PhoneIdentity(pair.getPrivate(), pair.getPublic());
        } catch (IllegalArgumentException expected) {
            return;
        }
        throw new AssertionError("a P-384 key was taken");
    }

    // ---- the switches

    void testASwitchAndroidUndoesIsWrittenLessOften() {
        io.nebulosa.adblazarus.AsksTests.run();
    }

    // ---- the second alarm

    void testTheSecondAlarmOnlyRingsForAServiceThatIsGone() {
        io.nebulosa.adblazarus.SoonTests.run();
    }

    // ---- the wifi of a phone that sleeps

    void testTheWifiIsBroughtBackAndNobodyIsBothered() {
        io.nebulosa.adblazarus.RejoinTests.run();
    }

    void testWhatIsBorrowedIsGivenBackAlsoAfterBeingKilled() {
        io.nebulosa.adblazarus.StayOnTests.run();
    }

    // ---- backoff

    void testBackoffGrowsAndStopsAtAMinute() {
        Backoff b = new Backoff(() -> 0.5);
        long[] want = {2, 4, 8, 16, 32, 60, 60, 60};
        for (long s : want) {
            equal(s * 1000, b.next(Backoff.Failure.NETWORK));
        }
    }

    void testARefusalByTheRelayIsRetriedSlowly() {
        Backoff b = new Backoff(() -> 0.5);
        for (long s : new long[] {30, 60, 120, 240, 300, 300}) {
            equal(s * 1000, b.next(Backoff.Failure.REFUSED));
        }
        equal(2_000L, b.next(Backoff.Failure.NETWORK));
        b.reset();
        equal(30_000L, b.next(Backoff.Failure.REFUSED));
    }

    void testEachWaitIsStretchedOrCutByUpToAQuarter() {
        equal(1_500L, new Backoff(() -> 0).next(Backoff.Failure.NETWORK));
        equal(2_500L, new Backoff(() -> 1).next(Backoff.Failure.NETWORK));
    }

    void testOnlyASessionThatLastedResetsTheBackoff() {
        Backoff b = new Backoff(() -> 0.5);
        b.next(Backoff.Failure.NETWORK);
        b.next(Backoff.Failure.NETWORK);
        b.sessionLasted(3_000);
        equal(8_000L, b.next(Backoff.Failure.NETWORK));
        b.sessionLasted(60_000);
        equal(2_000L, b.next(Backoff.Failure.NETWORK));
        b.reset();
        equal(2_000L, b.next(Backoff.Failure.NETWORK));
    }

    // ---- staying awake for the first retries

    /**
     * The worker's loop on a phone that is suspended whenever nothing holds it awake: a wait stands still until
     * the next alarm, which asks for an attempt at once. All in seconds of a clock on the wall.
     */
    private static final class Suspended implements Recovery.Lock {
        static final long ALARM_S = 300;
        static final long ATTEMPT_S = 2;
        static final long LAST_TRY_S = Recovery.LAST_TRY_MS / 1_000;
        private final Backoff backoff;
        private final Recovery recovery;
        private long now = 1_000;
        private long until;
        private long heldSince = -1;
        private long held;

        Suspended(double random, long left) {
            backoff = new Backoff(() -> random);
            recovery = new Recovery(this, left);
        }

        @Override
        public void hold(long ms) {
            equal(-1, heldSince);
            heldSince = now;
            until = now + ms / 1_000;
        }

        @Override
        public void release() {
            held += Math.min(now, until) - heldSince;
            heldSince = -1;
            until = 0;
        }

        void see(Tunnel.State state, boolean network) {
            recovery.look(state, network, now * 1_000);
        }

        /** A session of that many seconds is lost, and the port is free so long after. Returns how long it was down. */
        long loses(long session, long portFreeAfter) {
            see(Tunnel.State.CONNECTED, true);
            now += session;
            backoff.sessionLasted(session * 1_000);
            long lost = now;
            while (true) {
                see(Tunnel.State.WAITING, true);
                long wait = (backoff.next(Backoff.Failure.NETWORK) + 999) / 1_000;
                long alarm = (now / ALARM_S + 1) * ALARM_S;
                long lastTry = until - LAST_TRY_S;
                if (now + wait <= until) {
                    now += wait;
                } else if (now < lastTry) {
                    now = lastTry;
                } else {
                    now = alarm;
                }
                see(Tunnel.State.CONNECTING, true);
                now += ATTEMPT_S;
                if (now - lost >= portFreeAfter || now - lost > 86_400) {
                    see(Tunnel.State.CONNECTED, true);
                    return now - lost;
                }
            }
        }
    }

    void testWithNothingToKeepItAwakeARetryWaitsForTheAlarm() {
        equal(172, new Suspended(0.5, 0).loses(30, 1)); // lost at 1030 s, the alarm is at 1200, and 2 s to connect
    }

    void testAwakeForTheFirstRetriesItIsBackInSeconds() {
        equal(true, new Suspended(0.5, Recovery.MOST_MS).loses(30, 1) <= 5);
    }

    void testThePortIsTakenWhenTheRelayFreesItWithoutWaitingForAnAlarm() {
        for (double random : new double[] {0, 0.25, 0.5, 0.75, 1}) {
            for (long free = 0; free <= 80; free++) {
                Suspended phone = new Suspended(random, Recovery.MOST_MS);
                long down = phone.loses(90, free);
                equal(true, down <= 90);
                equal(down, phone.held);
            }
        }
    }

    void testAPortThatIsNeverFreeKeepsItAwakeOnce() {
        Suspended phone = new Suspended(0.5, Recovery.MOST_MS);
        phone.loses(90, 86_400);
        equal(Recovery.MOST_MS / 1_000, phone.held);
        equal(-1, phone.heldSince);
    }

    void testSessionsThatDropAtOnceShareOneRation() {
        Suspended phone = new Suspended(0.5, Recovery.MOST_MS);
        for (int i = 0; i < 100; i++) {
            phone.loses(5, 1);
        }
        equal(true, phone.held <= Recovery.MOST_MS / 1_000);
        phone.loses(60, 1); // a good one gives it back
        equal(true, phone.recovery.left() > 80_000);
    }

    void testOffLetsThePhoneSleep() {
        Suspended phone = new Suspended(0.5, Recovery.MOST_MS);
        phone.see(Tunnel.State.CONNECTING, true);
        equal(1_000, phone.heldSince);
        equal(0, phone.recovery.left()); // a process that ends here does not get it again
        phone.see(Tunnel.State.OFF, true);
        equal(-1, phone.heldSince);
        phone.see(Tunnel.State.CONNECTING, true);
        phone.recovery.rest(phone.now * 1_000);
        equal(-1, phone.heldSince);
        phone.see(Tunnel.State.WAITING, true);
        equal(-1, phone.heldSince);
    }

    void testWithNoNetworkNothingIsSpent() {
        Suspended phone = new Suspended(0.5, Recovery.MOST_MS);
        phone.see(Tunnel.State.WAITING, false);
        equal(-1, phone.heldSince);
        phone.see(Tunnel.State.WAITING, true);
        phone.now += 10;
        phone.see(Tunnel.State.WAITING, false);
        equal(-1, phone.heldSince);
        equal(80_000L, phone.recovery.left());
    }

    // ---- when adbd does not answer

    void testAdbdIsSwitchedOffAndOnAfterThreeSilentChecks() {
        AdbdHealth h = new AdbdHealth();
        equal(false, h.silent(0));
        equal(false, h.silent(1));
        h.answered();
        equal(false, h.silent(2));
        equal(false, h.silent(3));
        equal(true, h.silent(4));
    }

    void testAndNotTwiceWithinAQuarterOfAnHour() {
        AdbdHealth h = new AdbdHealth();
        for (long t = 0; t < 3; t++) {
            equal(t == 2, h.silent(t));
        }
        for (long t = 3; t < 10; t++) {
            equal(false, h.silent(t));
        }
        equal(true, h.silent(2 + AdbdHealth.BETWEEN_MS));
    }

    void testSilenceWithTheSwitchOffIsNotCounted() {
        AdbdHealth h = new AdbdHealth();
        h.silent(0);
        h.silent(1);
        h.off();
        equal(false, h.silent(2));
    }

    // ---- the port adbd listens on

    private static final List<InetAddress> OWN = addresses("192.0.2.10", "fe80::1");

    void testThePhonesOwnPortIsTaken() {
        AdbPorts p = new AdbPorts();
        equal(-1, p.port(AdbPorts.Kind.CONNECT));
        p.found(AdbPorts.Kind.CONNECT, "adb-A", 37001, addresses("192.0.2.10"), OWN);
        equal(37001, p.port(AdbPorts.Kind.CONNECT));
        equal(-1, p.port(AdbPorts.Kind.PAIRING));
    }

    void testAnotherDevicesPortIsIgnored() {
        AdbPorts p = new AdbPorts();
        p.found(AdbPorts.Kind.CONNECT, "adb-B", 40000, addresses("192.0.2.99"), OWN);
        equal(-1, p.port(AdbPorts.Kind.CONNECT));
        p.found(AdbPorts.Kind.CONNECT, "adb-A", 37001, addresses("192.0.2.10"), OWN);
        p.found(AdbPorts.Kind.CONNECT, "adb-B", 40000, addresses("192.0.2.99"), OWN);
        p.lost(AdbPorts.Kind.CONNECT, "adb-B");
        equal(37001, p.port(AdbPorts.Kind.CONNECT));
    }

    void testAChangedPortIsFollowed() {
        AdbPorts p = new AdbPorts();
        p.found(AdbPorts.Kind.CONNECT, "adb-A", 37001, addresses("192.0.2.10"), OWN);
        p.found(AdbPorts.Kind.CONNECT, "adb-A", 38002, addresses("192.0.2.10"), OWN);
        equal(38002, p.port(AdbPorts.Kind.CONNECT));
        p.lost(AdbPorts.Kind.CONNECT, "adb-A");
        equal(-1, p.port(AdbPorts.Kind.CONNECT));
    }

    void testAServiceThatMovedToAnotherHostIsDropped() {
        AdbPorts p = new AdbPorts();
        p.found(AdbPorts.Kind.CONNECT, "adb-A", 37001, addresses("192.0.2.10"), OWN);
        p.found(AdbPorts.Kind.CONNECT, "adb-A", 37001, addresses("192.0.2.55"), OWN);
        equal(-1, p.port(AdbPorts.Kind.CONNECT));
    }

    void testAPortAnnouncedAtNoAddressOfOursIsStillWorthAsking() throws Exception {
        AdbPorts p = new AdbPorts();
        p.found(AdbPorts.Kind.CONNECT, "adb-B", 40000, List.of(), OWN);
        p.found(AdbPorts.Kind.CONNECT, "adb-A", 37001, addresses("192.0.2.10"), OWN);
        equal(List.of(37001, 40000), p.announced(AdbPorts.Kind.CONNECT));
        p.lost(AdbPorts.Kind.CONNECT, "adb-B");
        equal(List.of(37001), p.announced(AdbPorts.Kind.CONNECT));
        p.clear();
        equal(List.of(), p.announced(AdbPorts.Kind.CONNECT));
    }

    // ---- finding the ports with no mDNS

    void testAdbdIsFoundAmongOtherServersByWhatItAnswers() throws Exception {
        try (Fake web = new Fake("HTTP/1.1 400 Bad\r\n"); Fake mute = new Fake(""); Fake adbd = new Fake(Fake.ADBD)) {
            Diary diary = new Diary();
            PortFinder f = finder(new AdbPorts(), diary, web, mute, adbd);
            equal(true, f.look());
            equal(adbd.port(), f.known());
            equal(true, diary.text().contains(adbd.port() + "=ADB"));
            equal(true, diary.text().contains(web.port() + "=OTHER"));
            try (Socket s = f.connect()) {
                equal(adbd.port(), s.getPort());
            }
        }
    }

    void testAdbdIsFollowedToItsNextPort() throws Exception {
        try (Fake next = new Fake(Fake.ADBD)) {
            PortFinder f;
            Fake was = new Fake(Fake.ADBD);
            f = finder(new AdbPorts(), new Diary(), was);
            equal(true, f.look());
            was.close();
            equal(false, f.look());
            AdbPorts told = new AdbPorts();
            f = finder(told, new Diary(), next);
            equal(true, f.look());
            equal(next.port(), f.known());
        }
    }

    void testAWrongAnnouncementIsAskedAndNotBelieved() throws Exception {
        try (Fake web = new Fake("HTTP/1.1 400 Bad\r\n"); Fake adbd = new Fake(Fake.ADBD)) {
            AdbPorts told = new AdbPorts();
            told.found(AdbPorts.Kind.CONNECT, "adb-X", web.port(), List.of(), OWN);
            PortFinder f = finder(told, new Diary(), web, adbd);
            equal(true, f.look());
            equal(adbd.port(), f.known());
        }
    }

    void testPairingGoesToTheServerThatTakesTheHello() throws Exception {
        byte[] hello = {0x16, 3, 1, 0, 2, 'h', 'i'};
        try (Fake other = new Fake("\u0015\u0003\u0001"); Fake adbd = new Fake(Fake.ADBD);
                Fake pairing = new Fake("\u0015\u0003\u0001", "\u0016\u0003\u0003")) {
            Diary diary = new Diary();
            PortFinder f = finder(new AdbPorts(), diary, other, adbd, pairing);
            PortFinder.Pairing p = f.pair(hello);
            equal(pairing.port(), p.socket.getPort());
            equal(0x16, (int) p.answered[0]);
            equal(3, p.answered.length);
            p.socket.close();
        }
    }

    void testWithNoCodeOnTheScreenNothingTakesTheHello() throws Exception {
        try (Fake adbd = new Fake(Fake.ADBD)) {
            Diary diary = new Diary();
            equal(null, finder(new AdbPorts(), diary, adbd).pair(new byte[] {0x16, 3, 1, 0, 0}));
            equal(true, diary.text().contains("is the code on the screen?"));
        }
    }

    void testATypedPairingPortNeedsNoSearch() throws Exception {
        try (Fake pairing = new Fake("\u0015\u0003\u0001", "\u0016\u0003\u0003")) {
            Diary diary = new Diary();
            PortFinder f = new PortFinder(new AdbPorts(), List::of, diary, () -> true, 1, 2);
            f.typed(pairing.port());
            PortFinder.Pairing p = f.pair(new byte[] {0x16, 3, 1, 0, 0});
            equal(pairing.port(), p.socket.getPort());
            equal(false, diary.text().contains("asked"));
            p.socket.close();
        }
    }

    void testWithWirelessDebuggingOffNothingIsSearched() throws Exception {
        Diary diary = new Diary();
        PortFinder f = new PortFinder(new AdbPorts(), List::of, diary, () -> false);
        equal(false, f.look());
        equal(null, f.pair(new byte[] {0x16, 3, 1, 0, 0}));
        equal(true, diary.text().contains("wireless debugging is off"));
        equal(false, diary.text().contains("in use"));
    }

    void testTheDiaryKeepsTheLastLinesAndCountsRepeats() {
        Diary d = new Diary();
        for (int i = 0; i < 200; i++) {
            d.add("line " + i);
        }
        d.add("same");
        d.add("same");
        d.add("same");
        equal(false, d.text().contains("line 100"));
        equal(true, d.text().contains("line 199"));
        equal(true, d.text().endsWith("2 more times)"));
    }

    private static PortFinder finder(AdbPorts told, Diary diary, Fake... there) {
        int least = 65535;
        int most = 1;
        for (Fake f : there) {
            least = Math.min(least, f.port());
            most = Math.max(most, f.port());
        }
        return new PortFinder(told, List::of, diary, () -> true, least, most);
    }

    /** A server that answers one thing to adb's greeting and another to a TLS hello. */
    private static final class Fake implements AutoCloseable {
        static final String ADBD = "STLS";
        private final ServerSocket server = new ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"));
        private final Thread serves;

        Fake(String toAdb) throws Exception {
            this(toAdb, "\u0015\u0003\u0001");
        }

        Fake(String toAdb, String toTls) throws Exception {
            serves = new Thread(() -> {
                while (!server.isClosed()) {
                    try (Socket s = server.accept()) {
                        int first = s.getInputStream().read();
                        s.getOutputStream().write((first == 0x16 ? toTls : toAdb).getBytes(StandardCharsets.ISO_8859_1));
                        s.shutdownOutput();
                        s.getInputStream().readAllBytes();
                    } catch (java.io.IOException e) {
                        continue; // closed under it by the test, or by a caller that had seen enough
                    }
                }
            });
            serves.setDaemon(true);
            serves.start();
        }

        int port() {
            return server.getLocalPort();
        }

        @Override
        public void close() throws java.io.IOException {
            server.close();
            try {
                serves.join(5000); // the port goes on listening until the thread is out of accept()
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }

    void testIpv6IsComparedWithoutItsInterface() throws Exception {
        AdbPorts p = new AdbPorts();
        InetAddress scoped = java.net.Inet6Address.getByAddress(null,
                InetAddress.getByName("fe80::1").getAddress(), 1);
        p.found(AdbPorts.Kind.CONNECT, "adb-A", 37001, List.of(scoped), OWN);
        equal(37001, p.port(AdbPorts.Kind.CONNECT));
    }

    // ---- which of adbd's two ports a connection is for

    void testTheFirstByteTellsPairingFromConnecting() {
        equal(AdbPorts.Kind.PAIRING, AdbPorts.kindOf((byte) 0x16)); // a TLS ClientHello
        equal(AdbPorts.Kind.CONNECT, AdbPorts.kindOf((byte) 'C'));  // adb's CNXN
        equal(null, AdbPorts.kindOf((byte) 'G'));
        equal(null, AdbPorts.kindOf((byte) 0));
    }

    // ---- the worker

    /**
     * The library wakes its caller with an interrupt when the relay answers the forward request.
     * One that arrived late once ended the worker, and the tunnel was never tried again
     * (2026-12-22, on the emulator).
     */
    void testAnInterruptDoesNotEndTheTunnel() throws Exception {
        java.net.ServerSocket taken = new java.net.ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"));
        int closed = taken.getLocalPort();
        taken.close();
        KeyPair pair = keyPair("secp256r1");
        java.util.concurrent.atomic.AtomicInteger attempts = new java.util.concurrent.atomic.AtomicInteger();
        Tunnel[] t = new Tunnel[1];
        t[0] = new Tunnel(TunnelSettings.parse(link("127.0.0.1", String.valueOf(closed), "u", "4040", hostKey())),
                new PhoneIdentity(pair.getPrivate(), pair.getPublic()),
                new PortFinder(new AdbPorts(), List::of, new Diary(), () -> true), new Diary(), () -> "", () -> {
                    if (t[0].state() == Tunnel.State.CONNECTING) {
                        attempts.incrementAndGet();
                    }
                });
        t[0].start();
        try {
            long until = System.nanoTime() + 6_000_000_000L; // the second attempt is due after 2 s
            while (attempts.get() < 2 && System.nanoTime() < until) {
                for (Thread each : Thread.getAllStackTraces().keySet()) {
                    if (each.getName().equals("tunnel")) {
                        each.interrupt();
                    }
                }
                Thread.sleep(100);
            }
            equal(true, attempts.get() >= 2);
        } finally {
            t[0].stop();
        }
    }

    // ---- helpers

    private static void equal(Object want, Object got) {
        if (want instanceof Number && got instanceof Number
                && ((Number) want).longValue() == ((Number) got).longValue()
                && !(want instanceof java.math.BigInteger)) {
            return;
        }
        if (want == null ? got != null : !want.equals(got)) {
            throw new AssertionError("wanted «" + want + "», got «" + got + "»");
        }
    }

    private static void refused(String named, String link) {
        try {
            TunnelSettings.parse(link);
        } catch (IllegalArgumentException e) {
            if (!e.getMessage().contains(named)) {
                throw new AssertionError("the refusal does not name «" + named + "»: " + e.getMessage());
            }
            return;
        }
        throw new AssertionError("taken: " + link);
    }

    private static String link(String host, String port, String user, String listen, String key) {
        return "adblazarus://tunnel?host=" + host + "&port=" + port + "&user=" + user + "&listen="
                + listen + "&hostkey=" + key;
    }

    private static List<InetAddress> addresses(String... text) {
        InetAddress[] out = new InetAddress[text.length];
        for (int i = 0; i < text.length; i++) {
            try {
                out[i] = InetAddress.getByName(text[i]);
            } catch (java.net.UnknownHostException e) {
                throw new AssertionError(e);
            }
        }
        return Arrays.asList(out);
    }

    private static KeyPair keyPair(String curve) throws Exception {
        KeyPairGenerator g = KeyPairGenerator.getInstance("EC");
        g.initialize(new ECGenParameterSpec(curve));
        return g.generateKeyPair();
    }

    private static byte[] blob(KeyPair pair) {
        PublicKey pub = pair.getPublic();
        return new PhoneIdentity(pair.getPrivate(), pub).getPublicKeyBlob();
    }

    private static String hostKey() throws Exception {
        return url(blob(keyPair("secp256r1")));
    }

    private static String url(byte[] b) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(b);
    }

    private static byte[] ssh(byte[]... fields) {
        ByteBuffer b = ByteBuffer.allocate(4096);
        for (byte[] f : fields) {
            b.putInt(f.length).put(f);
        }
        return Arrays.copyOf(b.array(), b.position());
    }

    private static byte[] field(ByteBuffer b) {
        byte[] out = new byte[b.getInt()];
        b.get(out);
        return out;
    }

    private static byte[] der(byte[] r, byte[] s) {
        ByteBuffer b = ByteBuffer.allocate(80);
        b.put((byte) 0x30).put((byte) (4 + r.length + s.length));
        b.put((byte) 2).put((byte) r.length).put(r).put((byte) 2).put((byte) s.length).put(s);
        return Arrays.copyOf(b.array(), b.position());
    }
}
