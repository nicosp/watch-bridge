package io.github.nicosp.watchbridge.app;

import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;

import java.security.KeyStore;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/**
 * Encrypts the stored WSM session key at rest with a hardware-backed AES-256-GCM
 * key in the AndroidKeyStore (never exportable, survives app reinstall only if
 * backup rules allow). Used by WatchService so the persisted ESAP key — which
 * re-establishes the secure watch session — is never on disk in the clear.
 *
 * Framework-only (android.security.keystore + javax.crypto), so no extra deps.
 */
final class KeyVault {
    private static final String ALIAS = "watchbridge.session.kek";
    private static final String TRANSFORM = "AES/GCM/NoPadding";
    private static final int IV_LEN = 12, TAG_BITS = 128;
    private KeyVault() {}

    private static SecretKey key() throws Exception {
        KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
        ks.load(null);
        if (ks.containsAlias(ALIAS))
            return ((KeyStore.SecretKeyEntry) ks.getEntry(ALIAS, null)).getSecretKey();
        KeyGenerator kg = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        kg.init(new KeyGenParameterSpec.Builder(ALIAS,
                    KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build());
        return kg.generateKey();
    }

    /** Returns IV(12) || ciphertext+tag. */
    static byte[] encrypt(byte[] plain) throws Exception {
        Cipher c = Cipher.getInstance(TRANSFORM);
        c.init(Cipher.ENCRYPT_MODE, key());
        byte[] iv = c.getIV();                 // 12-byte GCM IV
        byte[] ct = c.doFinal(plain);
        byte[] out = new byte[iv.length + ct.length];
        System.arraycopy(iv, 0, out, 0, iv.length);
        System.arraycopy(ct, 0, out, iv.length, ct.length);
        return out;
    }

    static byte[] decrypt(byte[] blob) throws Exception {
        if (blob == null || blob.length <= IV_LEN) throw new IllegalArgumentException("bad blob");
        byte[] iv = new byte[IV_LEN];
        System.arraycopy(blob, 0, iv, 0, IV_LEN);
        Cipher c = Cipher.getInstance(TRANSFORM);
        c.init(Cipher.DECRYPT_MODE, key(), new GCMParameterSpec(TAG_BITS, iv));
        return c.doFinal(blob, IV_LEN, blob.length - IV_LEN);
    }
}
