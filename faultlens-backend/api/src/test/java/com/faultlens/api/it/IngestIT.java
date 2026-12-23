package com.faultlens.api.it;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.faultlens.collector.kafka.LogEventProducer;
import com.faultlens.common.dto.LogEventDto;
import com.faultlens.common.enums.Severity;
import com.faultlens.processor.model.LogEntry;
import io.opentelemetry.proto.collector.logs.v1.ExportLogsServiceRequest;
import io.opentelemetry.proto.common.v1.AnyValue;
import io.opentelemetry.proto.common.v1.KeyValue;
import io.opentelemetry.proto.logs.v1.LogRecord;
import io.opentelemetry.proto.logs.v1.ResourceLogs;
import io.opentelemetry.proto.logs.v1.ScopeLogs;
import io.opentelemetry.proto.logs.v1.SeverityNumber;
import io.opentelemetry.proto.resource.v1.Resource;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.zip.GZIPOutputStream;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * P10 / 1.2 acceptance: applications push logs (simple JSON and OTLP/HTTP protobuf) with a
 * logs:ingest key bound to an HTTP source; they go through the normal pipeline (processor,
 * grouping) and show up under that source.
 */
class IngestIT extends AbstractIntegrationTest {
    private static final Duration TIMEOUT = Duration.ofSeconds(60);

    private final JdbcTemplate jdbc = ownerJdbc();
    @org.springframework.beans.factory.annotation.Autowired
    private LogEventProducer producer;

    private record Ingest(long sourceId, String token) {
    }

    private Ingest httpSourceWithKey() {
        ResponseEntity<JsonNode> source = exchange(HttpMethod.POST, "/api/v1/sources", adminToken(),
                Map.of("name", "http-it-" + UUID.randomUUID(), "type", "HTTP", "config", "{}", "enabled", true));
        assertThat(source.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        long sourceId = source.getBody().at("/data/id").asLong();

        ResponseEntity<JsonNode> key = exchange(HttpMethod.POST, "/api/v1/api-keys", adminToken(),
                Map.of("name", "ingest-it", "scopes", List.of("logs:ingest"), "source_id", sourceId));
        assertThat(key.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(key.getBody().at("/data/key/source_id").asLong()).isEqualTo(sourceId);
        return new Ingest(sourceId, key.getBody().at("/data/token").asText());
    }

    private Optional<LogEntry> stored(long sourceId, String marker) {
        return allRows(LogEntry.class).stream()
                .filter(e -> e.getSourceId() != null && e.getSourceId() == sourceId)
                .filter(e -> e.getMessage() != null && e.getMessage().contains(marker))
                .findFirst();
    }

    @Test
    void jsonLogsReachThePipelineUnderTheKeysSource() {
        Ingest ingest = httpSourceWithKey();
        String marker = "IngestIT-" + UUID.randomUUID();

        ResponseEntity<JsonNode> accepted = exchange(HttpMethod.POST, "/api/v1/ingest/logs", ingest.token(), List.of(
                Map.of("message", "checkout failed " + marker, "severity", "ERROR", "service_name", "orders",
                        "timestamp", Instant.now().toString(), "attributes", Map.of("sourceId", "1")),
                Map.of("message", "info line " + marker)));

        assertThat(accepted.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        assertThat(accepted.getBody().at("/data/accepted").asInt()).isEqualTo(2);
        LogEntry entry = await().atMost(TIMEOUT).until(() -> stored(ingest.sourceId(), "checkout failed " + marker), Optional::isPresent).orElseThrow();
        assertThat(entry.getServiceName()).isEqualTo("orders");
        assertThat(entry.getGroupId()).isNotNull();

        // The source shows as connected once something was pushed.
        await().atMost(TIMEOUT).until(() -> get("/api/v1/sources", adminToken()).getBody().at("/data").valueStream()
                .anyMatch(s -> s.at("/id").asLong() == ingest.sourceId() && "CONNECTED".equals(s.at("/health").asString())));
    }

    @Test
    void otlpProtobufLogsReachThePipeline() {
        Ingest ingest = httpSourceWithKey();
        String marker = "OtlpIT-" + UUID.randomUUID();
        long nanos = Instant.now().toEpochMilli() * 1_000_000L;
        ExportLogsServiceRequest export = ExportLogsServiceRequest.newBuilder()
                .addResourceLogs(ResourceLogs.newBuilder()
                        .setResource(Resource.newBuilder().addAttributes(KeyValue.newBuilder()
                                .setKey("service.name").setValue(AnyValue.newBuilder().setStringValue("payments"))))
                        .addScopeLogs(ScopeLogs.newBuilder().addLogRecords(LogRecord.newBuilder()
                                .setTimeUnixNano(nanos)
                                .setSeverityNumber(SeverityNumber.SEVERITY_NUMBER_WARN)
                                .setBody(AnyValue.newBuilder().setStringValue("card declined " + marker)))))
                .build();

        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(ingest.token());
        headers.setContentType(MediaType.parseMediaType("application/x-protobuf"));
        ResponseEntity<byte[]> response = rest.exchange("/v1/logs", HttpMethod.POST,
                new HttpEntity<>(export.toByteArray(), headers), byte[].class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getHeaders().getContentType().toString()).startsWith("application/x-protobuf");
        LogEntry entry = await().atMost(TIMEOUT).until(() -> stored(ingest.sourceId(), marker), Optional::isPresent).orElseThrow();
        assertThat(entry.getServiceName()).isEqualTo("payments");
        assertThat(entry.getSeverity().name()).isEqualTo("WARN");
    }

    @Test
    void clientCannotChooseTheProject() {
        Ingest ingest = httpSourceWithKey();
        long projectTwo = jdbc.queryForObject("""
                insert into projects (workspace_id, slug, name) values (1, ?, ?) returning id
                """, Long.class, "ingest-" + UUID.randomUUID().toString().replace("-", "").substring(0, 12),
                "Ingest project two");
        jdbc.update("update log_sources set project_id = ? where id = ?", projectTwo, ingest.sourceId());
        jdbc.update("update api_keys set project_id = ? where source_id = ?", projectTwo, ingest.sourceId());

        String restMarker = "rest-project-" + UUID.randomUUID();
        ResponseEntity<JsonNode> restAccepted = exchange(HttpMethod.POST, "/api/v1/ingest/logs", ingest.token(), List.of(
                Map.of("message", "REST " + restMarker, "severity", "INFO", "attributes",
                        Map.of("sourceId", "9223372036854775807", "source_id", "9223372036854775807",
                                "project_id", "1", "workspace_id", "1"))));
        assertThat(restAccepted.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);

        String otlpMarker = "otlp-project-" + UUID.randomUUID();
        Resource.Builder resource = Resource.newBuilder();
        resource.addAttributes(attribute("service.name", "payments"));
        resource.addAttributes(attribute("sourceId", "9223372036854775807"));
        resource.addAttributes(attribute("source_id", "9223372036854775807"));
        resource.addAttributes(attribute("project_id", "1"));
        resource.addAttributes(attribute("workspace_id", "1"));
        ExportLogsServiceRequest export = ExportLogsServiceRequest.newBuilder()
                .addResourceLogs(ResourceLogs.newBuilder().setResource(resource)
                        .addScopeLogs(ScopeLogs.newBuilder().addLogRecords(LogRecord.newBuilder()
                                .setTimeUnixNano(Instant.now().toEpochMilli() * 1_000_000L)
                                .setSeverityNumber(SeverityNumber.SEVERITY_NUMBER_INFO)
                                .setBody(AnyValue.newBuilder().setStringValue("OTLP " + otlpMarker)))))
                .build();
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(ingest.token());
        headers.setContentType(MediaType.parseMediaType("application/x-protobuf"));
        ResponseEntity<byte[]> otlpAccepted = rest.exchange("/v1/logs", HttpMethod.POST,
                new HttpEntity<>(export.toByteArray(), headers), byte[].class);
        assertThat(otlpAccepted.getStatusCode()).isEqualTo(HttpStatus.OK);

        LogEntry restEntry = await().atMost(TIMEOUT).until(
                () -> stored(ingest.sourceId(), restMarker).orElse(null), value -> value != null);
        LogEntry otlpEntry = await().atMost(TIMEOUT).until(
                () -> stored(ingest.sourceId(), otlpMarker).orElse(null), value -> value != null);
        assertThat(restEntry.getProjectId()).isEqualTo(projectTwo);
        assertThat(otlpEntry.getProjectId()).isEqualTo(projectTwo);
        assertThat(restEntry.getSourceId()).isEqualTo(ingest.sourceId());
        assertThat(otlpEntry.getSourceId()).isEqualTo(ingest.sourceId());
    }

    private static KeyValue attribute(String name, String value) {
        return KeyValue.newBuilder().setKey(name).setValue(AnyValue.newBuilder().setStringValue(value)).build();
    }

    @Test
    void usersAreRefusedBeforeAProjectIsAskedFor() {
        for (String path : List.of("/api/v1/ingest/logs", "/v1/logs")) {
            // The admin is ADMIN of the default project; neither that nor an unusable header changes the answer.
            for (String project : new String[] {null, Long.toString(DEFAULT_PROJECT), "abc", Long.toString(Long.MAX_VALUE)}) {
                ResponseEntity<JsonNode> refused = exchangeWithProjectHeader(project, HttpMethod.POST, path,
                        adminToken(), List.of(Map.of("message", "x")));
                assertThat(refused.getStatusCode()).as("%s with project %s", path, project).isEqualTo(HttpStatus.FORBIDDEN);
                assertThat(refused.getBody().at("/error/code").asText()).isEqualTo("ACCESS_DENIED");
            }
            assertThat(exchange(HttpMethod.POST, path, null, List.of(Map.of("message", "x"))).getStatusCode())
                    .isEqualTo(HttpStatus.UNAUTHORIZED);
        }
    }

    @Test
    void userTokensAndUnboundKeysCannotIngest() {
        assertThat(exchange(HttpMethod.POST, "/api/v1/ingest/logs", adminToken(), List.of(Map.of("message", "x")))
                .getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);

        ResponseEntity<JsonNode> noSource = exchange(HttpMethod.POST, "/api/v1/api-keys", adminToken(),
                Map.of("name", "bad", "scopes", List.of("logs:ingest")));
        assertThat(noSource.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(noSource.getBody().at("/error/code").asText()).isEqualTo("INVALID_API_KEY_SOURCE");

        ResponseEntity<JsonNode> deployKey = exchange(HttpMethod.POST, "/api/v1/api-keys", adminToken(),
                Map.of("name", "deploy", "scopes", List.of("deployments:write")));
        String token = deployKey.getBody().at("/data/token").asText();
        ResponseEntity<JsonNode> denied = exchange(HttpMethod.POST, "/api/v1/ingest/logs", token, List.of(Map.of("message", "x")));
        assertThat(denied.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(denied.getBody().at("/error/code").asText()).isEqualTo("API_KEY_SCOPE");
    }

    @Test
    void disabledSourcesAndInvalidPayloadsAreRefused() {
        Ingest ingest = httpSourceWithKey();

        ResponseEntity<JsonNode> invalid = exchange(HttpMethod.POST, "/api/v1/ingest/logs", ingest.token(),
                List.of(Map.of("severity", "ERROR")));
        assertThat(invalid.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(invalid.getBody().at("/error/code").asText()).isEqualTo("INVALID_LOG_RECORD");

        assertThat(exchange(HttpMethod.POST, "/api/v1/sources/" + ingest.sourceId() + "/disable", adminToken(), null)
                .getStatusCode()).isEqualTo(HttpStatus.OK);
        ResponseEntity<JsonNode> disabled = exchange(HttpMethod.POST, "/api/v1/ingest/logs", ingest.token(),
                List.of(Map.of("message", "x")));
        assertThat(disabled.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(disabled.getBody().at("/error/code").asText()).isEqualTo("SOURCE_DISABLED");
    }

    @Test
    void stores300CharPodNameAndNulInMessageAttributeAndCollectedLine() throws Exception {
        Ingest ingest = httpSourceWithKey();
        String ingestMarker = "NulIngest-" + UUID.randomUUID();
        String longPod = "p".repeat(300);

        ResponseEntity<JsonNode> accepted = exchange(HttpMethod.POST, "/api/v1/ingest/logs", ingest.token(), List.of(
                Map.of("message", "hello\u0000" + ingestMarker,
                        "pod_name", longPod,
                        "service_name", "s".repeat(300),
                        "attributes", Map.of("a\u0000k", "a\u0000v"))));
        assertThat(accepted.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);

        LogEntry ingested = await().atMost(TIMEOUT)
                .until(() -> stored(ingest.sourceId(), ingestMarker), Optional::isPresent)
                .orElseThrow();
        assertThat(ingested.getPodName()).hasSize(255);
        assertThat(ingested.getServiceName()).hasSize(255);
        assertThat(ingested.getMessage()).contains("hello" + ingestMarker).doesNotContain("\u0000");

        // Collected line path (SSH/file/Docker/K8s -> LogEventProducer -> processor -> PostgreSQL)
        ProjectSource collectedSource = createProjectSource();
        String collectedMarker = "NulCollected-" + UUID.randomUUID();
        producer.send(fromSource(collectedSource, LogEventDto.builder()
                .id(UUID.randomUUID().toString())
                .source("ssh")
                .podName("c".repeat(300))
                .serviceName("collector-svc")
                .severity(Severity.INFO)
                .message("line\u0000" + collectedMarker)
                .rawLine("line\u0000" + collectedMarker)
                .timestamp(Instant.now())
                .build())).get(10, java.util.concurrent.TimeUnit.SECONDS);

        LogEntry collected = await().atMost(TIMEOUT)
                .until(() -> stored(collectedSource.sourceId(), collectedMarker), Optional::isPresent)
                .orElseThrow();
        assertThat(collected.getPodName()).hasSize(255);
        assertThat(collected.getMessage()).contains("line" + collectedMarker).doesNotContain("\u0000");
        assertThat(collected.getRawLine()).contains("line" + collectedMarker).doesNotContain("\u0000");
    }

    @Test
    void gzipJsonAndOtlpProtobufLogsReachThePipeline() throws IOException {
        Ingest ingest = httpSourceWithKey();
        String jsonMarker = "GzipJsonIT-" + UUID.randomUUID();
        String jsonPayload = "[{\"message\":\"gzipped " + jsonMarker + "\",\"severity\":\"ERROR\",\"service_name\":\"orders\"}]";

        HttpHeaders jsonHeaders = new HttpHeaders();
        jsonHeaders.setBearerAuth(ingest.token());
        jsonHeaders.setContentType(MediaType.APPLICATION_JSON);
        jsonHeaders.set(HttpHeaders.CONTENT_ENCODING, "gzip");
        ResponseEntity<JsonNode> jsonResponse = rest.exchange("/api/v1/ingest/logs", HttpMethod.POST,
                new HttpEntity<>(gzip(jsonPayload.getBytes(StandardCharsets.UTF_8)), jsonHeaders), JsonNode.class);

        assertThat(jsonResponse.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        assertThat(jsonResponse.getBody().at("/data/accepted").asInt()).isEqualTo(1);
        LogEntry jsonEntry = await().atMost(TIMEOUT)
                .until(() -> stored(ingest.sourceId(), jsonMarker), Optional::isPresent)
                .orElseThrow();
        assertThat(jsonEntry.getServiceName()).isEqualTo("orders");

        String otlpMarker = "GzipOtlpIT-" + UUID.randomUUID();
        ExportLogsServiceRequest export = ExportLogsServiceRequest.newBuilder()
                .addResourceLogs(ResourceLogs.newBuilder()
                        .setResource(Resource.newBuilder().addAttributes(attribute("service.name", "payments")))
                        .addScopeLogs(ScopeLogs.newBuilder().addLogRecords(LogRecord.newBuilder()
                                .setTimeUnixNano(Instant.now().toEpochMilli() * 1_000_000L)
                                .setSeverityNumber(SeverityNumber.SEVERITY_NUMBER_ERROR)
                                .setBody(AnyValue.newBuilder().setStringValue("gzipped otlp " + otlpMarker)))))
                .build();

        HttpHeaders otlpHeaders = new HttpHeaders();
        otlpHeaders.setBearerAuth(ingest.token());
        otlpHeaders.setContentType(MediaType.parseMediaType("application/x-protobuf"));
        otlpHeaders.set(HttpHeaders.CONTENT_ENCODING, "gzip");
        ResponseEntity<byte[]> otlpResponse = rest.exchange("/v1/logs", HttpMethod.POST,
                new HttpEntity<>(gzip(export.toByteArray()), otlpHeaders), byte[].class);

        assertThat(otlpResponse.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(otlpResponse.getHeaders().getContentType().toString()).startsWith("application/x-protobuf");
        LogEntry otlpEntry = await().atMost(TIMEOUT)
                .until(() -> stored(ingest.sourceId(), otlpMarker), Optional::isPresent)
                .orElseThrow();
        assertThat(otlpEntry.getServiceName()).isEqualTo("payments");
        assertThat(otlpEntry.getSeverity().name()).isEqualTo("ERROR");
    }

    @Test
    void gzipBombAndUnsupportedEncodingAreRejected() throws IOException {
        Ingest ingest = httpSourceWithKey();

        byte[] bomb = gzipZeros(10 * 1024 * 1024); // ~10 KB on wire, 10 MB unpacked (> 5 MB limit)
        HttpHeaders bombHeaders = new HttpHeaders();
        bombHeaders.setBearerAuth(ingest.token());
        bombHeaders.setContentType(MediaType.APPLICATION_JSON);
        bombHeaders.set(HttpHeaders.CONTENT_ENCODING, "gzip");
        ResponseEntity<JsonNode> bombResponse = rest.exchange("/api/v1/ingest/logs", HttpMethod.POST,
                new HttpEntity<>(bomb, bombHeaders), JsonNode.class);

        assertThat(bombResponse.getStatusCode()).isEqualTo(HttpStatus.CONTENT_TOO_LARGE);
        assertThat(bombResponse.getBody().at("/error/code").asText()).isEqualTo("PAYLOAD_TOO_LARGE");
        assertThat(bombResponse.getBody().at("/error/message").asText()).containsIgnoringCase("unpacked");

        HttpHeaders unsupportedHeaders = new HttpHeaders();
        unsupportedHeaders.setBearerAuth(ingest.token());
        unsupportedHeaders.setContentType(MediaType.APPLICATION_JSON);
        unsupportedHeaders.set(HttpHeaders.CONTENT_ENCODING, "br");
        ResponseEntity<JsonNode> unsupportedResponse = rest.exchange("/api/v1/ingest/logs", HttpMethod.POST,
                new HttpEntity<>("[{\"message\":\"x\"}]".getBytes(StandardCharsets.UTF_8), unsupportedHeaders),
                JsonNode.class);

        assertThat(unsupportedResponse.getStatusCode()).isEqualTo(HttpStatus.UNSUPPORTED_MEDIA_TYPE);
        assertThat(unsupportedResponse.getBody().at("/error/code").asText()).isEqualTo("UNSUPPORTED_ENCODING");
    }

    @Test
    void otlpProtobufErrorsReturnJsonWhenClientAcceptsProtobuf() throws IOException {
        Ingest ingest = httpSourceWithKey();
        MediaType protobuf = MediaType.parseMediaType("application/x-protobuf");
        ObjectMapper mapper = new ObjectMapper();

        HttpHeaders brHeaders = new HttpHeaders();
        brHeaders.setBearerAuth(ingest.token());
        brHeaders.setContentType(protobuf);
        brHeaders.setAccept(List.of(protobuf));
        brHeaders.set(HttpHeaders.CONTENT_ENCODING, "br");
        ResponseEntity<byte[]> brResponse = rest.exchange("/v1/logs", HttpMethod.POST,
                new HttpEntity<>(new byte[] {1, 2, 3}, brHeaders), byte[].class);

        assertThat(brResponse.getStatusCode()).isEqualTo(HttpStatus.UNSUPPORTED_MEDIA_TYPE);
        assertThat(brResponse.getHeaders().getContentType()).isNotNull();
        assertThat(brResponse.getHeaders().getContentType().isCompatibleWith(MediaType.APPLICATION_JSON)).isTrue();
        JsonNode brBody = mapper.readTree(brResponse.getBody());
        assertThat(brBody.at("/error/code").asText()).isEqualTo("UNSUPPORTED_ENCODING");

        byte[] corruptGzip = gzip("corrupt".getBytes(StandardCharsets.UTF_8));
        corruptGzip[corruptGzip.length - 1] ^= 0x01;
        HttpHeaders corruptHeaders = new HttpHeaders();
        corruptHeaders.setBearerAuth(ingest.token());
        corruptHeaders.setContentType(protobuf);
        corruptHeaders.setAccept(List.of(protobuf));
        corruptHeaders.set(HttpHeaders.CONTENT_ENCODING, "gzip");
        ResponseEntity<byte[]> corruptResponse = rest.exchange("/v1/logs", HttpMethod.POST,
                new HttpEntity<>(corruptGzip, corruptHeaders), byte[].class);

        assertThat(corruptResponse.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(corruptResponse.getHeaders().getContentType()).isNotNull();
        assertThat(corruptResponse.getHeaders().getContentType().isCompatibleWith(MediaType.APPLICATION_JSON)).isTrue();
        JsonNode corruptBody = mapper.readTree(corruptResponse.getBody());
        assertThat(corruptBody.at("/error/code").asText()).isEqualTo("INVALID_OTLP");
    }

    private static byte[] gzip(byte[] data) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (GZIPOutputStream gz = new GZIPOutputStream(out)) {
            gz.write(data);
        }
        return out.toByteArray();
    }

    private static byte[] gzipZeros(int totalBytes) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] chunk = new byte[65_536];
        try (GZIPOutputStream gz = new GZIPOutputStream(out)) {
            int remaining = totalBytes;
            while (remaining > 0) {
                int n = Math.min(chunk.length, remaining);
                gz.write(chunk, 0, n);
                remaining -= n;
            }
        }
        return out.toByteArray();
    }
}
