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
        /**
         * Only on {@code SOLE_OWNER} (workspace names), {@code OWNERSHIP_TRANSFER_REQUIRED}
         * (workspace slugs) and {@code INVITATION_EMAIL_MISMATCH} (the invited address, masked): what the
         * error is about.
         */
        @JsonInclude(JsonInclude.Include.NON_NULL)
        private List<String> details;
        /** Only on {@code OWNERSHIP_TRANSFER_REQUIRED}: the workspaces to hand over, slug and name. */
        @JsonInclude(JsonInclude.Include.NON_NULL)
        private List<WorkspaceRef> workspaces;
    }

    /** A workspace named in an error. */
    public record WorkspaceRef(String slug, String name) {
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
     * Creates an error response body that lists workspaces: their slugs in {@code details}, as other
     * errors list strings, and slug plus name in {@code workspaces}.
     */
    public static ErrorEnvelope withWorkspaces(String code, String message, List<WorkspaceRef> workspaces) {
        return ErrorEnvelope.builder()
                .success(false)
                .error(ErrorBody.builder().code(code).message(message).timestamp(Instant.now())
                        .details(workspaces.stream().map(WorkspaceRef::slug).toList())
                        .workspaces(workspaces).build())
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
