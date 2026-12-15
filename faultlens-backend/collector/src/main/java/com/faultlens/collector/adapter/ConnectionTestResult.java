package com.faultlens.collector.adapter;

/**
 * Result of testing connectivity to a log source.
 *
 * <p>For SSH sources, {@code hostKeyFingerprint} and {@code hostKeyType} carry the server's
 * presented host key (OpenSSH {@code SHA256:<base64>} and algorithm such as {@code ssh-ed25519})
 * when the fingerprint is not yet stored, differs from the stored one, or matched successfully.
 */
public record ConnectionTestResult(
        boolean connected,
        String hostKeyFingerprint,
        String hostKeyType,
        String errorCode,
        String errorMessage) {

    public static ConnectionTestResult of(boolean connected) {
        return new ConnectionTestResult(connected, null, null, null, null);
    }

    public static ConnectionTestResult connected(String hostKeyFingerprint, String hostKeyType) {
        return new ConnectionTestResult(true, hostKeyFingerprint, hostKeyType, null, null);
    }

    public static ConnectionTestResult failed(
            String errorCode, String errorMessage, String hostKeyFingerprint, String hostKeyType) {
        return new ConnectionTestResult(false, hostKeyFingerprint, hostKeyType, errorCode, errorMessage);
    }
}
