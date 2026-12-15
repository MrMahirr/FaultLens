package com.faultlens.api.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.time.Instant;
import java.util.List;
import lombok.Builder;
import lombok.Data;

@Data
@Builder
public class ErrorEnvelope {
    private boolean success;
    private ErrorBody error;

    @Data
    @Builder
    public static class ErrorBody {
        private String code;
        private String message;
        private Instant timestamp;
        /** Only on {@code SLUG_TAKEN}: the next free slug. */
        @JsonInclude(JsonInclude.Include.NON_NULL)
        private String suggestion;
        /** Only on {@code SOLE_OWNER}: the workspaces that would be left without an owner. */
        @JsonInclude(JsonInclude.Include.NON_NULL)
        private List<String> details;
    }

    /**
     * Creates a standard error response body.
     */
    public static ErrorEnvelope of(String code, String message) {
        return of(code, message, null);
    }

    /**
     * Creates an error response body that also offers the client a replacement value.
     */
    public static ErrorEnvelope of(String code, String message, String suggestion) {
        return ErrorEnvelope.builder()
                .success(false)
                .error(ErrorBody.builder().code(code).message(message).timestamp(Instant.now())
                        .suggestion(suggestion).build())
                .build();
    }

    /**
     * Creates an error response body that lists what the error is about.
     */
    public static ErrorEnvelope withDetails(String code, String message, List<String> details) {
        return ErrorEnvelope.builder()
                .success(false)
                .error(ErrorBody.builder().code(code).message(message).timestamp(Instant.now())
                        .details(details).build())
                .build();
    }
}
