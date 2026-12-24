package io.nebulosa.adblazarus.tunnel;

import java.util.HashMap;
import java.util.Map;

/**
 * Where the tunnel goes. All of it arrives at run time in one link, pasted or opened:
 *
 * <pre>adblazarus://tunnel?host=H&amp;port=22&amp;user=U&amp;listen=N&amp;hostkey=K</pre>
 *
 * K is the relay's public host key (the base64 field of its .pub file; the URL-safe alphabet
 * without padding is what {@link #toLink} writes). A setting that is missing, repeated, unknown or
 * malformed refuses the whole link.
 */
public final class TunnelSettings {
    static final String PREFIX = "adblazarus://tunnel?";

    public final String host;
    public final int port;
    public final String user;
    /** The loopback port the relay listens on for this phone. */
    public final int listenPort;
    public final HostKeyPin pin;

    private TunnelSettings(String host, int port, String user, int listenPort, HostKeyPin pin) {
        this.host = host;
        this.port = port;
        this.user = user;
        this.listenPort = listenPort;
        this.pin = pin;
    }

    /** Reads a link; an IllegalArgumentException says which part is wrong. */
    public static TunnelSettings parse(String text) {
        // A chat or a mail may break the line; no setting holds a blank.
        String link = text == null ? "" : text.replaceAll("\\s+", "");
        if (link.isEmpty()) {
            throw new IllegalArgumentException("the settings are empty");
        }
        if (!link.startsWith(PREFIX)) {
            throw new IllegalArgumentException("the settings do not start with " + PREFIX);
        }
        Map<String, String> given = new HashMap<>();
        for (String part : link.substring(PREFIX.length()).split("&")) {
            int eq = part.indexOf('=');
            String name = eq < 0 ? part : part.substring(0, eq);
            if (!name.matches("host|port|user|listen|hostkey")) {
                throw new IllegalArgumentException("unknown setting: " + name);
            }
            if (given.put(name, eq < 0 ? "" : part.substring(eq + 1)) != null) {
                throw new IllegalArgumentException(name + " is given twice");
            }
        }
        String host = given.getOrDefault("host", "");
        if (!host.matches("[A-Za-z0-9]([A-Za-z0-9.-]*[A-Za-z0-9])?|[0-9A-Fa-f]*:[0-9A-Fa-f:.]+")) {
            throw new IllegalArgumentException("host is not a name or an address: " + host);
        }
        String user = given.getOrDefault("user", "");
        if (!user.matches("[a-z_][a-z0-9_-]{0,31}")) {
            throw new IllegalArgumentException("user is not an account name: " + user);
        }
        return new TunnelSettings(host, number("port", given.getOrDefault("port", "22"), 1), user,
                number("listen", given.getOrDefault("listen", ""), 1024),
                HostKeyPin.parse(given.getOrDefault("hostkey", "")));
    }

    private static int number(String name, String text, int least) {
        int n = text.matches("[0-9]{1,5}") ? Integer.parseInt(text) : -1;
        if (n < least || n > 65535) {
            throw new IllegalArgumentException(name + " is not a port from " + least + " to 65535: " + text);
        }
        return n;
    }

    public String toLink() {
        return PREFIX + "host=" + host + "&port=" + port + "&user=" + user + "&listen=" + listenPort
                + "&hostkey=" + pin.toText();
    }
}
