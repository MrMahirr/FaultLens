package com.faultlens.api.dto;

/**
 * Connection state shown on the Sources page (values match the frontend's ConnectionStatus).
 */
public enum SourceStatus {
    /** Enabled and either streaming via a collector adapter or ready to receive pushed logs (HTTP). */
    CONNECTED,
    /** Enabled, but its adapter is not running (refused its config, failed or gave up) or its status is {@code ERROR}. */
    WARNING,
    /** Disabled by the user. */
    DISCONNECTED;

    /**
     * Derives the state from the stored flag and whether the source is active without error
     * (collected by a live adapter, or a pushed source not in {@code ERROR}).
     */
    public static SourceStatus of(boolean enabled, boolean streaming) {
        if (!enabled) {
            return DISCONNECTED;
        }
        return streaming ? CONNECTED : WARNING;
    }
}
