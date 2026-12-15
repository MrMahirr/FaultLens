package com.faultlens.collector.adapter;

import com.jcraft.jsch.HostKey;
import com.jcraft.jsch.HostKeyRepository;
import com.jcraft.jsch.UserInfo;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;
import java.util.regex.Pattern;

/**
 * Custom JSch {@link HostKeyRepository} that verifies a remote SSH server's host key against a
 * single pinned OpenSSH SHA-256 fingerprint ({@code SHA256:<base64>}), or probes the server's
 * fingerprint without ever accepting the connection.
 *
 * <p>Used with {@code StrictHostKeyChecking=yes}, returning {@link #NOT_INCLUDED} (in probe mode)
 * or {@link #CHANGED} (on mismatch) causes JSch to abort immediately after key exchange — before
 * any user credentials are sent or remote commands executed.
 */
public final class SshHostKeyVerifier implements HostKeyRepository {
    /** Matches OpenSSH SHA-256 fingerprints ({@code ssh-keygen -lf}), allowing optional trailing '='. */
    public static final Pattern FINGERPRINT_PATTERN = Pattern.compile("^SHA256:[A-Za-z0-9+/]{43}=?$");

    private final String expectedFingerprint;
    private final boolean probeMode;

    private volatile String observedFingerprint;
    private volatile String observedKeyType;
    private volatile boolean matched;
    private volatile boolean mismatch;

    private SshHostKeyVerifier(String expectedFingerprint, boolean probeMode) {
        this.expectedFingerprint = expectedFingerprint;
        this.probeMode = probeMode;
    }

    /**
     * Creates a verifier that accepts only the given SHA-256 fingerprint.
     */
    public static SshHostKeyVerifier verify(String expectedFingerprint) {
        String normalized = normalizeFingerprint(expectedFingerprint);
        if (!isValidFingerprint(normalized)) {
            throw new IllegalArgumentException("Invalid SSH host key fingerprint");
        }
        return new SshHostKeyVerifier(normalized, false);
    }

    /**
     * Creates a probing verifier that captures the server's host key and always rejects the
     * handshake so no authentication takes place.
     */
    public static SshHostKeyVerifier probe() {
        return new SshHostKeyVerifier(null, true);
    }

    /**
     * Normalizes an OpenSSH SHA-256 fingerprint by trimming whitespace and stripping optional
     * Base64 trailing padding.
     */
    public static String normalizeFingerprint(String fingerprint) {
        if (fingerprint == null) {
            return null;
        }
        String trimmed = fingerprint.trim();
        if (trimmed.endsWith("=") && trimmed.length() == "SHA256:".length() + 44) {
            return trimmed.substring(0, trimmed.length() - 1);
        }
        return trimmed;
    }

    /**
     * Returns true when the given value matches OpenSSH {@code SHA256:<base64>} format.
     */
    public static boolean isValidFingerprint(String fingerprint) {
        return fingerprint != null && FINGERPRINT_PATTERN.matcher(fingerprint.trim()).matches();
    }

    /**
     * Computes the OpenSSH {@code SHA256:<base64>} fingerprint (no trailing {@code =}) of a raw
     * SSH host key blob, matching {@code ssh-keygen -lf}.
     */
    public static String computeSha256Fingerprint(byte[] key) {
        if (key == null || key.length == 0) {
            throw new IllegalArgumentException("Host key bytes are required");
        }
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(key);
            return "SHA256:" + Base64.getEncoder().withoutPadding().encodeToString(digest);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 algorithm unavailable", ex);
        }
    }

    /**
     * Extracts the SSH key algorithm name (e.g. {@code ssh-ed25519}, {@code ssh-rsa}) from the
     * RFC 4253 length-prefixed wire format of a public host key blob.
     */
    public static String extractKeyType(byte[] key) {
        if (key == null || key.length < 4) {
            return "unknown";
        }
        int length = ((key[0] & 0xFF) << 24)
                | ((key[1] & 0xFF) << 16)
                | ((key[2] & 0xFF) << 8)
                | (key[3] & 0xFF);
        if (length <= 0 || length > key.length - 4 || length > 128) {
            return "unknown";
        }
        return new String(key, 4, length, StandardCharsets.US_ASCII);
    }

    @Override
    public int check(String host, byte[] key) {
        if (key == null || key.length == 0) {
            return NOT_INCLUDED;
        }
        String actual = computeSha256Fingerprint(key);
        this.observedFingerprint = actual;
        this.observedKeyType = extractKeyType(key);

        if (probeMode) {
            return NOT_INCLUDED;
        }
        if (MessageDigest.isEqual(
                expectedFingerprint.getBytes(StandardCharsets.UTF_8),
                actual.getBytes(StandardCharsets.UTF_8))) {
            this.matched = true;
            return OK;
        }
        this.mismatch = true;
        return CHANGED;
    }

    @Override
    public void add(HostKey hostkey, UserInfo ui) {
        // Never trust or persist unknown host keys automatically.
    }

    @Override
    public void remove(String host, String type) {
        // No mutable store.
    }

    @Override
    public void remove(String host, String type, byte[] key) {
        // No mutable store.
    }

    @Override
    public String getKnownHostsRepositoryID() {
        return "faultlens-pinned-host-key";
    }

    @Override
    public HostKey[] getHostKey() {
        return new HostKey[0];
    }

    @Override
    public HostKey[] getHostKey(String host, String type) {
        return new HostKey[0];
    }

    public String observedFingerprint() {
        return observedFingerprint;
    }

    public String observedKeyType() {
        return observedKeyType;
    }

    public boolean isMatched() {
        return matched;
    }

    public boolean isMismatch() {
        return mismatch;
    }
}
