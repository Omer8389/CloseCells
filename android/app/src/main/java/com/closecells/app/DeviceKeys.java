package com.closecells.app;

import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;

import java.io.IOException;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.spec.ECGenParameterSpec;

final class DeviceKeys {
    private static final String KEY_ALIAS = "closecells.pairing.v1";
    private static final String MESSAGE_ALIAS = "closecells.message.v1";
    private static KeyPair identity;

    private DeviceKeys() {}

    static synchronized KeyPair messageKeys() throws GeneralSecurityException, IOException {
        KeyStore store = KeyStore.getInstance("AndroidKeyStore");
        store.load(null);
        KeyStore.Entry saved = store.getEntry(MESSAGE_ALIAS, null);
        if (saved instanceof KeyStore.PrivateKeyEntry) {
            KeyStore.PrivateKeyEntry key = (KeyStore.PrivateKeyEntry) saved;
            return new KeyPair(key.getCertificate().getPublicKey(), key.getPrivateKey());
        }
        KeyPairGenerator generator = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_RSA, "AndroidKeyStore");
        generator.initialize(new KeyGenParameterSpec.Builder(MESSAGE_ALIAS, KeyProperties.PURPOSE_DECRYPT)
                .setKeySize(2048).setDigests(KeyProperties.DIGEST_SHA256)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_RSA_OAEP).build());
        return generator.generateKeyPair();
    }

    static synchronized KeyPair identity() throws GeneralSecurityException, IOException {
        if (identity != null) return identity;
        KeyStore store = KeyStore.getInstance("AndroidKeyStore");
        store.load(null);
        KeyStore.Entry existing = store.getEntry(KEY_ALIAS, null);
        if (existing instanceof KeyStore.PrivateKeyEntry) {
            KeyStore.PrivateKeyEntry entry = (KeyStore.PrivateKeyEntry) existing;
            identity = new KeyPair(entry.getCertificate().getPublicKey(), entry.getPrivateKey());
        } else {
            KeyPairGenerator generator = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore");
            generator.initialize(new KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_SIGN)
                    .setAlgorithmParameterSpec(new ECGenParameterSpec("secp256r1"))
                    .setDigests(KeyProperties.DIGEST_SHA256).build());
            identity = generator.generateKeyPair();
        }
        return identity;
    }


}
