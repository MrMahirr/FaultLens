package com.faultlens.api.ingest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.faultlens.common.enums.Severity;
import io.opentelemetry.proto.collector.logs.v1.ExportLogsServiceRequest;
import io.opentelemetry.proto.common.v1.AnyValue;
import io.opentelemetry.proto.common.v1.KeyValue;
import io.opentelemetry.proto.logs.v1.LogRecord;
import io.opentelemetry.proto.logs.v1.ResourceLogs;
import io.opentelemetry.proto.logs.v1.ScopeLogs;
import io.opentelemetry.proto.logs.v1.SeverityNumber;
import io.opentelemetry.proto.resource.v1.Resource;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Collections;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import tools.jackson.databind.ObjectMapper;

class OtlpLogDecoderTest {
    private static final long NANOS = 1_762_509_600_123_456_789L; // 2025-11-07T10:00:00.123456789Z

    private final OtlpLogDecoder decoder = new OtlpLogDecoder(new ObjectMapper(), 5000);

    private static ExpansionBudget budget() {
        return new ExpansionBudget(32L * 1024 * 1024);
    }

    private static KeyValue attr(String key, String value) {
        return KeyValue.newBuilder().setKey(key).setValue(AnyValue.newBuilder().setStringValue(value)).build();
    }

    @Test
    void mapsResourceAndRecordAttributesFromProtobuf() {
        ExportLogsServiceRequest request = ExportLogsServiceRequest.newBuilder()
                .addResourceLogs(ResourceLogs.newBuilder()
                        .setResource(Resource.newBuilder()
                                .addAttributes(attr("service.name", "orders"))
                                .addAttributes(attr("k8s.namespace.name", "prod"))
                                .addAttributes(attr("k8s.pod.name", "orders-7d9f"))
                                .addAttributes(attr("k8s.container.name", "app"))
                                .addAttributes(attr("k8s.cluster.name", "eu-1")))
                        .addScopeLogs(ScopeLogs.newBuilder()
                                .addLogRecords(LogRecord.newBuilder()
                                        .setTimeUnixNano(NANOS)
                                        .setSeverityNumber(SeverityNumber.SEVERITY_NUMBER_ERROR)
                                        .setBody(AnyValue.newBuilder().setStringValue("Payment failed"))
                                        .addAttributes(attr("exception.stacktrace", "java.lang.IllegalStateException: x\n\tat a.B.c(B.java:1)"))
                                        .addAttributes(attr("order.id", "42"))
                                        .addAttributes(KeyValue.newBuilder().setKey("retries")
                                                .setValue(AnyValue.newBuilder().setIntValue(3))))))
                .build();

        List<PushedLog> logs = decoder.decodeProtobuf(request.toByteArray(), budget());

        assertThat(logs).hasSize(1);
        PushedLog log = logs.getFirst();
        assertThat(log.timestamp()).isEqualTo(Instant.ofEpochSecond(1_762_509_600L, 123_456_789L));
        assertThat(log.severity()).isEqualTo(Severity.ERROR);
        assertThat(log.message()).isEqualTo("Payment failed");
        assertThat(log.stackTrace()).startsWith("java.lang.IllegalStateException");
        assertThat(log.serviceName()).isEqualTo("orders");
        assertThat(log.namespace()).isEqualTo("prod");
        assertThat(log.podName()).isEqualTo("orders-7d9f");
        assertThat(log.containerName()).isEqualTo("app");
        assertThat(log.cluster()).isEqualTo("eu-1");
        assertThat(log.attributes()).containsEntry("order.id", "42").containsEntry("retries", "3")
                .doesNotContainKeys("service.name", "exception.stacktrace");
    }

    @Test
    void decodesTheOtlpJsonEncoding() {
        String json = """
                {"resourceLogs":[{"resource":{"attributes":[{"key":"service.name","value":{"stringValue":"web"}}]},
                  "scopeLogs":[{"logRecords":[
                    {"timeUnixNano":"%d","severityNumber":13,"body":{"stringValue":"slow request"},
                     "attributes":[{"key":"http.status","value":{"intValue":"504"}}]},
                    {"observedTimeUnixNano":"%d","severityText":"fatal","body":{"stringValue":"out of memory"}}
                  ]}]}]}""".formatted(NANOS, NANOS);

        List<PushedLog> logs = decoder.decodeJson(json.getBytes(StandardCharsets.UTF_8), budget());

        assertThat(logs).hasSize(2);
        assertThat(logs.get(0).severity()).isEqualTo(Severity.WARN);
        assertThat(logs.get(0).serviceName()).isEqualTo("web");
        assertThat(logs.get(0).attributes()).containsEntry("http.status", "504");
        assertThat(logs.get(1).severity()).isEqualTo(Severity.CRITICAL); // from severity_text
        assertThat(logs.get(1).timestamp()).isNotNull();                 // observed time as fallback
    }

    @Test
    void usesTheExceptionWhenTheRecordHasNoBody() {
        PushedLog log = OtlpLogDecoder.toPushedLog(0, 17, null, null, new java.util.LinkedHashMap<>(java.util.Map.of(
                "exception.type", "java.net.SocketTimeoutException", "exception.message", "Read timed out")), budget());

        assertThat(log.message()).isEqualTo("java.net.SocketTimeoutException: Read timed out");
        assertThat(log.timestamp()).isNull();
    }

    @Test
    void mapsSeverityNumberRanges() {
        assertThat(OtlpLogDecoder.fromSeverityNumber(0)).isNull();
        assertThat(OtlpLogDecoder.fromSeverityNumber(1)).isEqualTo(Severity.TRACE);
        assertThat(OtlpLogDecoder.fromSeverityNumber(8)).isEqualTo(Severity.DEBUG);
        assertThat(OtlpLogDecoder.fromSeverityNumber(9)).isEqualTo(Severity.INFO);
        assertThat(OtlpLogDecoder.fromSeverityNumber(16)).isEqualTo(Severity.WARN);
        assertThat(OtlpLogDecoder.fromSeverityNumber(20)).isEqualTo(Severity.ERROR);
        assertThat(OtlpLogDecoder.fromSeverityNumber(24)).isEqualTo(Severity.CRITICAL);
    }

    @Test
    void rejectsGarbage() {
        assertThatThrownBy(() -> decoder.decodeProtobuf(new byte[] {(byte) 0xff, 0x01, 0x02}, budget()))
                .isInstanceOf(IngestRejectedException.class).hasMessageContaining("OTLP");
        assertThatThrownBy(() -> decoder.decodeJson("{not json".getBytes(StandardCharsets.UTF_8), budget()))
                .isInstanceOf(IngestRejectedException.class);
    }

    /** A resource with these attributes and {@code records} records that have no body. */
    private static byte[] bodyless(int records, List<KeyValue> resource) {
        ScopeLogs.Builder scope = ScopeLogs.newBuilder();
        for (int i = 0; i < records; i++) {
            scope.addLogRecords(LogRecord.getDefaultInstance());
        }
        return ExportLogsServiceRequest.newBuilder()
                .addResourceLogs(ResourceLogs.newBuilder()
                        .setResource(Resource.newBuilder().addAllAttributes(resource))
                        .addScopeLogs(scope))
                .build().toByteArray();
    }

    private static String bodylessJson(int records, String resourceAttributes) {
        return "{\"resourceLogs\":[{\"resource\":{\"attributes\":[" + resourceAttributes + "]},"
                + "\"scopeLogs\":[{\"logRecords\":[" + String.join(",", Collections.nCopies(records, "{}")) + "]}]}]}";
    }

    private static String jsonAttr(String key, String value) {
        return "{\"key\":\"" + key + "\",\"value\":{\"stringValue\":\"" + value + "\"}}";
    }

    private static void assertRefused(ThrowingCallable decode, String code) {
        assertThatThrownBy(decode).isInstanceOfSatisfying(IngestRejectedException.class, ex -> {
            assertThat(ex.getStatus()).isEqualTo(HttpStatus.CONTENT_TOO_LARGE);
            assertThat(ex.getErrorCode()).isEqualTo(code);
        });
    }

    @Test
    void skipsAKvlistItemWithoutAKey() {
        String json = """
                {"resourceLogs":[{"scopeLogs":[{"logRecords":[{"body":{"kvlistValue":{"values":[
                  {"value":{"stringValue":"orphan"}},"text",{"key":"a","value":{"stringValue":"b"}}]}}}]}]}]}""";

        assertThat(decoder.decodeJson(json.getBytes(StandardCharsets.UTF_8), budget()))
                .singleElement().satisfies(log -> assertThat(log.message()).isEqualTo("{a=b}"));
    }

    @Test
    void answers400ForNodesOfTheWrongShape() {
        for (String record : new String[] {
                "{\"body\":{\"stringValue\":{}}}", "{\"severityText\":[]}", "{\"timeUnixNano\":{}}",
                "{\"timeUnixNano\":1e300}", "{\"attributes\":[{\"key\":{},\"value\":{\"stringValue\":\"v\"}}]}"}) {
            byte[] json = ("{\"resourceLogs\":[{\"scopeLogs\":[{\"logRecords\":[" + record + "]}]}]}")
                    .getBytes(StandardCharsets.UTF_8);

            assertThatThrownBy(() -> decoder.decodeJson(json, budget())).as(record)
                    .isInstanceOfSatisfying(IngestRejectedException.class,
                            ex -> assertThat(ex.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST));
        }
    }

    @Test
    void refusesASharedExceptionTextThatEveryRecordWouldCopy() {
        String large = "x".repeat(100_000);
        byte[] proto = bodyless(1_000, List.of(attr("exception.type", "Boom"), attr("exception.message", large)));
        String json = bodylessJson(1_000, jsonAttr("exception.type", "Boom") + "," + jsonAttr("exception.message", large));
        ExpansionBudget small = new ExpansionBudget(1_000_000);

        assertRefused(() -> decoder.decodeProtobuf(proto, small), "PAYLOAD_TOO_LARGE");
        assertRefused(() -> decoder.decodeJson(json.getBytes(StandardCharsets.UTF_8), new ExpansionBudget(1_000_000)),
                "PAYLOAD_TOO_LARGE");
    }

    @Test
    void refusesManyResourceAttributesCopiedForManyRecords() {
        List<KeyValue> resource = IntStream.range(0, 1_000).mapToObj(i -> attr("a" + i, "v")).toList();
        String jsonResource = IntStream.range(0, 1_000).mapToObj(i -> jsonAttr("a" + i, "v"))
                .collect(Collectors.joining(","));
        byte[] proto = bodyless(1_000, resource);
        byte[] json = bodylessJson(1_000, jsonResource).getBytes(StandardCharsets.UTF_8);

        assertRefused(() -> decoder.decodeProtobuf(proto, budget()), "PAYLOAD_TOO_LARGE");
        assertRefused(() -> decoder.decodeJson(json, budget()), "PAYLOAD_TOO_LARGE");
    }

    @Test
    void stopsAtTheRecordLimitBeforeMappingFurtherRecords() {
        OtlpLogDecoder two = new OtlpLogDecoder(new ObjectMapper(), 2);

        assertThat(two.decodeProtobuf(bodyless(2, List.of()), budget())).hasSize(2);
        assertRefused(() -> two.decodeProtobuf(bodyless(3, List.of()), budget()), "TOO_MANY_RECORDS");
        assertThat(two.decodeJson(bodylessJson(2, "").getBytes(StandardCharsets.UTF_8), budget())).hasSize(2);
        assertRefused(() -> two.decodeJson(bodylessJson(3, "").getBytes(StandardCharsets.UTF_8), budget()),
                "TOO_MANY_RECORDS");
    }
}
