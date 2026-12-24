package com.faultlens.collector.adapter;

import com.faultlens.collector.model.LogSource;
import com.faultlens.common.dto.LogEventDto;
import com.faultlens.common.enums.LogSourceType;

public interface LogSourceAdapter {
    /**
     * Returns the source type supported by this adapter.
     */
    LogSourceType getType();

    /**
     * Starts streaming source logs to the callback.
     */
    void startStreaming(LogSource source, SourceSink onEvent);

    /**
     * Stops streaming for a source id.
     */
    void stopStreaming(String sourceId);

    /**
     * True while the running source may be connected to an address that only a workspace with
     * {@link com.faultlens.common.tenant.HostSourcePermissions the permission} may reach.
     */
    default boolean mayReachInternalNetwork(String sourceId) {
        return false;
    }

    /**
     * Tests whether the source can be reached.
     */
    boolean testConnection(LogSource source);

    /**
     * Tests whether the source can be reached and returns optional diagnostic details
     * (such as an SSH server's host key fingerprint and key type).
     */
    default ConnectionTestResult testConnectionDetailed(LogSource source) {
        return ConnectionTestResult.of(testConnection(source));
    }
}
