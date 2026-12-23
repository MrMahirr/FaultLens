package com.faultlens.api.ingest;

import com.faultlens.api.security.ApiKeyAuthFilter;
import com.faultlens.common.dto.ApiResponse;
import com.faultlens.common.tenant.TenantContext;
import io.opentelemetry.proto.collector.logs.v1.ExportLogsServiceResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.parameters.RequestBody;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * Log ingest for applications (P10 / 1.2). Only API keys with the {@code logs:ingest} scope may
 * call it (not user tokens); the key decides the source.
 *
 * <ul>
 *   <li>{@code POST /api/v1/ingest/logs} — simple JSON (see {@link JsonLogDecoder}), answers
 *       {@code 202 {"accepted": n}}.</li>
 *   <li>{@code POST /v1/logs} — OTLP/HTTP, protobuf ({@code application/x-protobuf}) or JSON,
 *       answers {@code 200} with an {@code ExportLogsServiceResponse} in the same encoding; the
 *       OpenTelemetry Collector's {@code otlphttp} exporter can point straight at the API.</li>
 * </ul>
 */
@RestController
@PreAuthorize("hasAuthority('SCOPE_logs:ingest')")
public class IngestController {
    static final MediaType PROTOBUF = MediaType.parseMediaType("application/x-protobuf");

    private final IngestService service;
    private final JsonLogDecoder jsonDecoder;
    private final OtlpLogDecoder otlpDecoder;
    private final IngestBodyReader bodyReader;
    private final long maxExpandedBytes;
    private final IngestSlots slots;

    public IngestController(IngestService service, JsonLogDecoder jsonDecoder, OtlpLogDecoder otlpDecoder,
                            IngestSlots slots, IngestBodyReader bodyReader,
                            @Value("${faultlens.ingest.max-expanded-bytes:33554432}") long maxExpandedBytes) {
        this.service = service;
        this.jsonDecoder = jsonDecoder;
        this.otlpDecoder = otlpDecoder;
        this.bodyReader = bodyReader;
        this.maxExpandedBytes = maxExpandedBytes;
        this.slots = slots;
    }

    @PostMapping(path = "/api/v1/ingest/logs", consumes = MediaType.APPLICATION_JSON_VALUE)
    // Read raw (JsonLogDecoder); documented here. OpenApiConfig adds the array and {"logs": [...]}
    // forms next to the single record.
    @RequestBody(required = true, content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
            schema = @Schema(implementation = IngestLogRequest.class)))
    @ResponseStatus(HttpStatus.ACCEPTED)
    public ResponseEntity<ApiResponse<Map<String, Integer>>> ingestJson(HttpServletRequest request) throws IOException {
        IngestBodyReader.RawBody raw = bodyReader.read(request); // before the slot: a slow upload must not hold one
        try (IngestSlots.Slot slot = acquireSlot()) {
            byte[] body = bodyReader.unpack(raw, "INVALID_JSON"); // inside the slot: waiting requests stay compact
            raw = null;
            List<PushedLog> records = jsonDecoder.decode(body);
            body = null;
            int accepted = service.ingest(sourceOf(request), records, "json", new ExpansionBudget(maxExpandedBytes));
            return ResponseEntity.status(HttpStatus.ACCEPTED).body(ApiResponse.ok(Map.of("accepted", accepted)));
        }
    }

    // One OTLP operation with two encodings: both handlers share the id (OpenApiConfig).
    @Operation(operationId = "ingestOtlpLogs")
    @RequestBody(required = true, description = "OTLP ExportLogsServiceRequest, protobuf encoding",
            content = @Content(mediaType = "application/x-protobuf", schema = @Schema(type = "string", format = "binary")))
    @PostMapping(path = "/v1/logs", consumes = "application/x-protobuf", produces = "application/x-protobuf")
    public ResponseEntity<byte[]> ingestOtlpProtobuf(HttpServletRequest request) throws IOException {
        IngestBodyReader.RawBody raw = bodyReader.read(request);
        try (IngestSlots.Slot slot = acquireSlot()) {
            byte[] body = bodyReader.unpack(raw, "INVALID_OTLP");
            raw = null;
            ExpansionBudget budget = new ExpansionBudget(maxExpandedBytes);
            List<PushedLog> records = otlpDecoder.decodeProtobuf(body, budget);
            body = null;
            service.ingest(sourceOf(request), records, "otlp", budget);
        }
        return ResponseEntity.ok().contentType(PROTOBUF)
                .body(ExportLogsServiceResponse.getDefaultInstance().toByteArray());
    }

    // One OTLP operation with two encodings: both handlers share the id (OpenApiConfig).
    @Operation(operationId = "ingestOtlpLogs")
    @RequestBody(required = true, description = "OTLP ExportLogsServiceRequest, JSON encoding",
            content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE, schema = @Schema(type = "object",
                    description = "OTLP/HTTP JSON (resourceLogs[].scopeLogs[].logRecords[]), see opentelemetry-proto")))
    @PostMapping(path = "/v1/logs", consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<Map<String, Object>> ingestOtlpJson(HttpServletRequest request) throws IOException {
        IngestBodyReader.RawBody raw = bodyReader.read(request);
        try (IngestSlots.Slot slot = acquireSlot()) {
            byte[] body = bodyReader.unpack(raw, "INVALID_OTLP");
            raw = null;
            ExpansionBudget budget = new ExpansionBudget(maxExpandedBytes);
            List<PushedLog> records = otlpDecoder.decodeJson(body, budget);
            body = null;
            service.ingest(sourceOf(request), records, "otlp", budget);
        }
        return ResponseEntity.ok(Map.of()); // ExportLogsServiceResponse with no partial_success
    }

    /** A slot of the workspace of the API key (its filter set the tenant context). */
    private IngestSlots.Slot acquireSlot() {
        return slots.acquire(TenantContext.requireProjectScope().workspaceId());
    }

    private static Long sourceOf(HttpServletRequest request) {
        return request.getAttribute(ApiKeyAuthFilter.SOURCE_ATTRIBUTE) instanceof Long id ? id : null;
    }
}
