package io.nebulosa.adblazarus.tunnel;

import com.jcraft.jsch.HostKey;
import com.jcraft.jsch.HostKeyRepository;
import com.jcraft.jsch.UserInfo;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;

/** The one host key the relay may show. Nothing adds a second one, and no question is asked. */
public final class HostKeyPin implements HostKeyRepository {
    private final byte[] key;
    private final String type;

    private HostKeyPin(byte[] key, String type) {
        this.key = key;
        this.type = type;
    }

    static HostKeyPin parse(String text) {
        byte[] key;
        try {
            key = Base64.getUrlDecoder().decode(text.replace('+', '-').replace('/', '_'));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("hostkey is not base64", e);
        }
        String type = null;
        ByteBuffer b = ByteBuffer.wrap(key);
        int fields = 0;
        while (b.remaining() >= 4) {
            int length = b.getInt();
            if (length <= 0 || length > b.remaining()) {
                break;
            }
            byte[] field = new byte[length];
            b.get(field);
            if (fields++ == 0) {
                type = new String(field, StandardCharsets.US_ASCII);
            }
        }
        if (type == null) {
            throw new IllegalArgumentException("hostkey is missing or is not an SSH public key");
        }
        // Android offers the library no Ed25519, so a relay is pinned by another of its keys.
        if (!type.matches("ecdsa-sha2-nistp(256|384|521)|ssh-rsa")) {
            throw new IllegalArgumentException(
                    "hostkey must be of type ecdsa-sha2-nistp256 (or 384, 521) or ssh-rsa");
        }
        if (fields != 3 || b.hasRemaining()) {
            throw new IllegalArgumentException("hostkey is cut short or damaged");
        }
        return new HostKeyPin(key, type);
    }

    String type() {
        return type;
    }

    /** The host key algorithms to ask the relay for: only those the pinned key can answer. */
    String algorithms() {
        return type.equals("ssh-rsa") ? "rsa-sha2-512,rsa-sha2-256" : type;
    }

    String toText() {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(key);
    }

    /** As `ssh-keygen -l` prints it, to compare by eye. */
    public String fingerprint() {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(key);
            return "SHA256:" + Base64.getEncoder().withoutPadding().encodeToString(hash);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    @Override
    public int check(String host, byte[] shown) {
        return MessageDigest.isEqual(key, shown) ? OK : CHANGED;
    }

    @Override
    public void add(HostKey hostkey, UserInfo ui) {
        throw new UnsupportedOperationException("the relay's host key is pinned");
    }

    @Override
    public void remove(String host, String type) {
        throw new UnsupportedOperationException("the relay's host key is pinned");
    }

    @Override
    public void remove(String host, String type, byte[] key) {
        throw new UnsupportedOperationException("the relay's host key is pinned");
    }

    @Override
    public String getKnownHostsRepositoryID() {
        return "pinned";
    }

    @Override
    public HostKey[] getHostKey() {
        return new HostKey[0];
    }

    @Override
    public HostKey[] getHostKey(String host, String type) {
        return new HostKey[0];
    }
}
