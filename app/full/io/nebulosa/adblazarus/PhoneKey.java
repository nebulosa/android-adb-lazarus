package io.nebulosa.adblazarus;

import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;

import io.nebulosa.adblazarus.tunnel.PhoneIdentity;

import java.io.IOException;
import java.security.GeneralSecurityException;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.PrivateKey;
import java.security.spec.ECGenParameterSpec;

/** The key this phone shows the relay: made here once, kept by Android's key store, never exported. */
final class PhoneKey {
    private static final String STORE = "AndroidKeyStore";
    private static final String ALIAS = "tunnel";

    private PhoneKey() {}

    static synchronized PhoneIdentity get() throws GeneralSecurityException {
        KeyStore store = KeyStore.getInstance(STORE);
        try {
            store.load(null);
        } catch (IOException e) {
            throw new GeneralSecurityException("the key store did not open", e);
        }
        if (!store.containsAlias(ALIAS)) {
            KeyPairGenerator g = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, STORE);
            g.initialize(new KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_SIGN)
                    .setAlgorithmParameterSpec(new ECGenParameterSpec("secp256r1"))
                    .setDigests(KeyProperties.DIGEST_SHA256)
                    .build());
            g.generateKeyPair();
        }
        return new PhoneIdentity((PrivateKey) store.getKey(ALIAS, null),
                store.getCertificate(ALIAS).getPublicKey());
    }
}
