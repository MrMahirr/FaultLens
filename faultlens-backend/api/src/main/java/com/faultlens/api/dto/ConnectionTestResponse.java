package com.faultlens.api.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.faultlens.collector.adapter.ConnectionTestResult;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.annotation.JsonNaming;

/**
 * Result of a source connection test: {@code {"connected": true}} for simple sources, plus
 * optional SSH host key details ({@code host_key_fingerprint}, {@code host_key_type}) and
 * structured error fields ({@code error_code}, {@code error_message}) when probing or failing.
 */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
@JsonInclude(JsonInclude.Include.NON_NULL)
public record ConnectionTestResponse(
        boolean connected,
        String hostKeyFingerprint,
        String hostKeyType,
        String errorCode,
        String errorMessage) {

    public ConnectionTestResponse(boolean connected) {
        this(connected, null, null, null, null);
    }

    public static ConnectionTestResponse from(ConnectionTestResult result) {
        return new ConnectionTestResponse(
                result.connected(),
                result.hostKeyFingerprint(),
                result.hostKeyType(),
                result.errorCode(),
                result.errorMessage());
    }
}
