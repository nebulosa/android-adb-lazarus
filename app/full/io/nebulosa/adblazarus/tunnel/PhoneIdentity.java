package io.nebulosa.adblazarus.tunnel;

import com.jcraft.jsch.Identity;

import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.Signature;
import java.security.interfaces.ECPublicKey;
import java.util.Arrays;
import java.util.Base64;

/**
 * The phone's SSH key, an ECDSA P-256 pair. The private half is only ever asked to sign, so it can
 * be one that Android's key store holds and never hands out.
 */
public final class PhoneIdentity implements Identity {
    static final String TYPE = "ecdsa-sha2-nistp256";
    private static final int COORDINATE = 32;

    private final PrivateKey key;
    private final byte[] blob;

    public PhoneIdentity(PrivateKey key, PublicKey pub) {
        ECPublicKey ec = (ECPublicKey) pub;
        if (ec.getParams().getCurve().getField().getFieldSize() != COORDINATE * 8) {
            throw new IllegalArgumentException("the key is not on the P-256 curve");
        }
        byte[] point = new byte[1 + 2 * COORDINATE];
        point[0] = 4; // uncompressed
        putCoordinate(ec.getW().getAffineX(), point, 1);
        putCoordinate(ec.getW().getAffineY(), point, 1 + COORDINATE);
        this.key = key;
        this.blob = strings(ascii(TYPE), ascii("nistp256"), point);
    }

    /** The line an authorized_keys file takes. */
    public String publicLine(String comment) {
        return TYPE + " " + Base64.getEncoder().encodeToString(blob) + " " + comment;
    }

    @Override
    public byte[] getPublicKeyBlob() {
        return blob.clone();
    }

    @Override
    public byte[] getSignature(byte[] data) {
        try {
            Signature s = Signature.getInstance("SHA256withECDSA");
            s.initSign(key);
            s.update(data);
            // DER: 30 len, 02 len r, 02 len s. With P-256 every length fits in one byte.
            byte[] der = s.sign();
            int rAt = 4;
            int sAt = rAt + der[3] + 2;
            byte[] r = Arrays.copyOfRange(der, rAt, rAt + der[3]);
            byte[] t = Arrays.copyOfRange(der, sAt, sAt + der[sAt - 1]);
            return strings(ascii(TYPE), strings(r, t));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("the phone's key could not sign: " + e.getMessage(), e);
        }
    }

    @Override
    public String getAlgName() {
        return TYPE;
    }

    @Override
    public String getName() {
        return "phone";
    }

    @Override
    public boolean setPassphrase(byte[] passphrase) {
        return true;
    }

    @Override
    public boolean isEncrypted() {
        return false;
    }

    @Override
    public void clear() {
        // Nothing to wipe: this object holds a handle to the private key, or the caller's own.
    }

    private static byte[] ascii(String s) {
        return s.getBytes(StandardCharsets.US_ASCII);
    }

    private static void putCoordinate(BigInteger n, byte[] to, int at) {
        byte[] b = n.toByteArray(); // may carry a leading zero, or be short
        int length = Math.min(b.length, COORDINATE);
        System.arraycopy(b, b.length - length, to, at + COORDINATE - length, length);
    }

    /** SSH's encoding: each field after its length, four bytes. */
    private static byte[] strings(byte[]... fields) {
        int size = 0;
        for (byte[] f : fields) {
            size += 4 + f.length;
        }
        ByteBuffer b = ByteBuffer.allocate(size);
        for (byte[] f : fields) {
            b.putInt(f.length).put(f);
        }
        return b.array();
    }
}
