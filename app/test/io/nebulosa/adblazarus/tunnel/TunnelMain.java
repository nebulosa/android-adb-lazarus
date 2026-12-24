package io.nebulosa.adblazarus.tunnel;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.spec.ECGenParameterSpec;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.Base64;
import java.util.List;

/**
 * The app's own tunnel, run on a computer for the end-to-end test. What Android gives the app
 * (the key store, mDNS, the network's comings and goings) arrives here as files and as commands on
 * stdin: `connect PORT`, `pairing PORT`, `network`, `check`, `stop`, `start`. Each change of state is a line.
 *
 * <pre>TunnelMain key DIR | TunnelMain run DIR LINK KEEPALIVE_MS</pre>
 */
public final class TunnelMain {
    public static void main(String[] args) throws Exception {
        Path dir = Path.of(args[1]);
        if (args[0].equals("key")) {
            KeyPairGenerator g = KeyPairGenerator.getInstance("EC");
            g.initialize(new ECGenParameterSpec("secp256r1"));
            KeyPair made = g.generateKeyPair();
            Files.write(dir.resolve("key.der"), made.getPrivate().getEncoded());
            Files.write(dir.resolve("pub.der"), made.getPublic().getEncoded());
            // the same key as ssh reads it, to try with ssh itself what the relay refuses
            Files.writeString(dir.resolve("key.pem"), "-----BEGIN PRIVATE KEY-----\n"
                    + Base64.getMimeEncoder(64, "\n".getBytes(StandardCharsets.US_ASCII))
                            .encodeToString(made.getPrivate().getEncoded())
                    + "\n-----END PRIVATE KEY-----\n");
            System.out.println(new PhoneIdentity(made.getPrivate(), made.getPublic()).publicLine("adb-lazarus"));
            return;
        }
        KeyFactory f = KeyFactory.getInstance("EC");
        PhoneIdentity id = new PhoneIdentity(
                f.generatePrivate(new PKCS8EncodedKeySpec(Files.readAllBytes(dir.resolve("key.der")))),
                f.generatePublic(new X509EncodedKeySpec(Files.readAllBytes(dir.resolve("pub.der")))));
        AdbPorts ports = new AdbPorts();
        Tunnel[] t = new Tunnel[1];
        Diary diary = new Diary();
        PortFinder finder = new PortFinder(ports, List::of, diary, () -> true);
        t[0] = new Tunnel(TunnelSettings.parse(args[2]), id, finder, diary, () -> "a computer standing in for a phone", () -> System.out.println(
                System.currentTimeMillis() + " " + t[0].state() + " open=" + t[0].connections()
                        + " error=" + t[0].lastError()), Integer.parseInt(args[3]));
        t[0].start();
        List<InetAddress> own = List.of(InetAddress.getByName("192.0.2.10"));
        BufferedReader in = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.US_ASCII));
        for (String line = in.readLine(); line != null; line = in.readLine()) {
            String[] word = line.trim().split(" ");
            switch (word[0]) {
                case "connect":
                    ports.found(AdbPorts.Kind.CONNECT, "adb-fake", Integer.parseInt(word[1]), own, own);
                    break;
                case "pairing":
                    ports.found(AdbPorts.Kind.PAIRING, "adb-fake", Integer.parseInt(word[1]), own, own);
                    break;
                case "network":
                    t[0].networkChanged();
                    break;
                case "check":
                    t[0].check();
                    break;
                case "stop":
                    t[0].stop();
                    break;
                case "start":
                    t[0].start();
                    break;
                default:
                    throw new IllegalArgumentException(line);
            }
        }
    }
}
