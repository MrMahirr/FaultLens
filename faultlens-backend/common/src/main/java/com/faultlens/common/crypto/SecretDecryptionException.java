package com.faultlens.common.crypto;

/**
 * Thrown when an encrypted secret cannot be parsed or authenticated (missing/wrong key, tampered
 * ciphertext or tag, or mismatched AAD such as a value copied to another row).
 *
 * <p>Messages and causes must never include plaintext, ciphertext, or key material.
 */
public class SecretDecryptionException extends RuntimeException {
    public SecretDecryptionException(String message) {
        super(message);
    }
}
