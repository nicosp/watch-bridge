package io.github.nicosp.watchbridge.transport.secure;

/** Per-service-channel encryption, backing the blob's AppCipher. The app only
 *  ever encrypts/decrypts whole payloads; nothing else leaks from the blob. */
public interface CipherChannel {
    byte[] encrypt(byte[] plain);
    byte[] decrypt(byte[] cipher);
    void close();
}
