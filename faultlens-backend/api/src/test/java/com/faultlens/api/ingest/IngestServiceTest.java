package com.faultlens.api.ingest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.faultlens.collector.kafka.LogEventProducer;
import com.faultlens.collector.model.LogSource;
import com.faultlens.collector.repository.LogSourceRepository;
import com.faultlens.collector.service.CollectorOrchestrator;
import com.faultlens.common.dto.LogEventDto;
import com.faultlens.common.enums.LogSourceType;
import com.faultlens.common.enums.Severity;
import com.faultlens.common.tenant.DailyLineQuota;
import com.faultlens.common.tenant.DailyLineQuota.Reservation;
import com.faultlens.common.tenant.TenantContext;
import io.opentelemetry.proto.collector.logs.v1.ExportLogsServiceRequest;
import io.opentelemetry.proto.common.v1.AnyValue;
import io.opentelemetry.proto.common.v1.KeyValue;
import io.opentelemetry.proto.logs.v1.LogRecord;
import io.opentelemetry.proto.logs.v1.ResourceLogs;
import io.opentelemetry.proto.logs.v1.ScopeLogs;
import io.opentelemetry.proto.resource.v1.Resource;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpStatus;
import org.springframework.kafka.support.serializer.JacksonJsonSerializer;
import tools.jackson.databind.ObjectMapper;

class IngestServiceTest {
    private final LogEventProducer producer = mock(LogEventProducer.class);
    private final LogSourceRepository sources = mock(LogSourceRepository.class);
    private final CollectorOrchestrator orchestrator = mock(CollectorOrchestrator.class);
    private final DailyLineQuota dailyLines = mock(DailyLineQuota.class);
    private final IngestService service = new IngestService(producer, sources, orchestrator, dailyLines, 3, 200, 1000);
    private static final Reservation COUNTED = new Reservation(true, 1L, 1, LocalDate.of(2026, 1, 1), 100);

    private final LogSource http = new LogSource();

    @BeforeEach
    void setUp() {
        http.setId(5L);
        http.setName("orders-http");
        http.setType(LogSourceType.HTTP);
        http.setEnabled(true);
        http.setWorkspaceId(1L);
        http.setProjectId(2L);
        when(sources.findByIdAndProjectId(5L, 2L)).thenReturn(Optional.of(http));
        when(producer.send(any())).thenReturn(CompletableFuture.completedFuture(null));
        when(dailyLines.reserve(anyLong(), anyLong())).thenReturn(COUNTED);
    }

    /** The default budget of a request. */
    private static ExpansionBudget budget() {
        return new ExpansionBudget(32L * 1024 * 1024);
    }

    /** As the API key filter runs it: in the project of the key. */
    private int ingest(Long sourceId, List<PushedLog> records, String format) {
        return TenantContext.runAs(1L, 2L, () -> service.ingest(sourceId, records, format, budget()));
    }

    private static PushedLog log(String message) {
        return new PushedLog(null, Severity.ERROR, message, null, "orders", null, null, null, null, Map.of());
    }

    @Test
    void publishesEachRecordUnderTheKeysSource() {
        PushedLog record = new PushedLog(null, null, "Payment failed", "java.lang.X: y\n\tat a.B.c(B.java:1)",
                "orders", "prod", "pod-1", "app", "eu", Map.of("sourceId", "999", "stream", "stderr", "order", "42"));

        assertThat(ingest(5L, List.of(record, log("second")), "json")).isEqualTo(2);

        ArgumentCaptor<LogEventDto> sent = ArgumentCaptor.forClass(LogEventDto.class);
        verify(producer, times(2)).send(sent.capture());
        LogEventDto event = sent.getAllValues().getFirst();
        assertThat(event.getLabels()).containsEntry("sourceId", "5")   // not the client's 999
                .containsEntry("order", "42").containsEntry("ingest", "json").doesNotContainKey("stream");
        assertThat(event.getMessage()).isEqualTo("Payment failed\njava.lang.X: y\n\tat a.B.c(B.java:1)");
        assertThat(event.getTimestamp()).isNotNull();
        assertThat(event.getSource()).isEqualTo("orders-http");
        verify(orchestrator).recordPushed(http);
    }

    @Test
    void truncatesVeryLongMessages() {
        LogEventDto event = service.toEvent(http, log("x".repeat(500)), "json");

        assertThat(event.getMessage()).hasSize(201).endsWith("…");
    }

    @Test
    void cutsMetadataFieldsTo255AndStripsNulWithoutSplittingSurrogates() {
        String emoji = "\uD83D\uDE00";
        PushedLog record = new PushedLog(
                null,
                Severity.ERROR,
                "bad\u0000msg",
                "trace\u0000line",
                "s".repeat(300),
                "n".repeat(254) + emoji + "z",
                "p".repeat(300),
                "c\u0000" + "c".repeat(300),
                "k".repeat(300),
                Map.of("attr\u0000key", "attr\u0000val"));

        LogEventDto event = service.toEvent(http, record, "json");

        assertThat(event.getMessage()).isEqualTo("badmsg\ntraceline");
        assertThat(event.getRawLine()).isEqualTo("badmsg\ntraceline");
        assertThat(event.getServiceName()).hasSize(255);
        assertThat(event.getNamespace()).isEqualTo("n".repeat(254));
        assertThat(event.getPodName()).hasSize(255);
        assertThat(event.getContainerName()).hasSize(255).doesNotContain("\u0000");
        assertThat(event.getCluster()).hasSize(255);
        assertThat(event.getLabels()).containsEntry("attrkey", "attrval");

        // A message consisting solely of NUL bytes is rejected as blank.
        assertThatThrownBy(() -> ingest(5L, List.of(log("\u0000\u0000")), "json"))
                .isInstanceOfSatisfying(IngestRejectedException.class,
                        ex -> assertThat(ex.getErrorCode()).isEqualTo("INVALID_LOG_RECORD"));
    }

    @Test
    void rejectsWholeRequestsBeforeWritingAnything() {
        assertThatThrownBy(() -> ingest(5L, List.of(log("a"), log("b"), log("c"), log("d")), "json"))
                .isInstanceOfSatisfying(IngestRejectedException.class,
                        ex -> assertThat(ex.getStatus()).isEqualTo(HttpStatus.CONTENT_TOO_LARGE));
        assertThatThrownBy(() -> ingest(5L, List.of(log("a"), log(" ")), "json"))
                .hasMessageContaining("Record 1");
        verify(producer, never()).send(any());
    }

    @Test
    void refusesKeysWithoutAUsableSource() {
        assertThatThrownBy(() -> ingest(null, List.of(log("a")), "json"))
                .isInstanceOfSatisfying(IngestRejectedException.class,
                        ex -> assertThat(ex.getErrorCode()).isEqualTo("API_KEY_NO_SOURCE"));

        http.setEnabled(false);
        assertThatThrownBy(() -> ingest(5L, List.of(log("a")), "json"))
                .isInstanceOfSatisfying(IngestRejectedException.class,
                        ex -> assertThat(ex.getStatus()).isEqualTo(HttpStatus.CONFLICT));

        http.setEnabled(true);
        http.setType(LogSourceType.SSH);
        assertThatThrownBy(() -> ingest(5L, List.of(log("a")), "json"))
                .isInstanceOfSatisfying(IngestRejectedException.class,
                        ex -> assertThat(ex.getStatus()).isEqualTo(HttpStatus.FORBIDDEN));
    }

    @Test
    void refusesASourceOfAnotherProject() {
        http.setProjectId(3L);
        when(sources.findByIdAndProjectId(5L, 2L)).thenReturn(Optional.empty());
        when(sources.findByIdAndProjectId(5L, 3L)).thenReturn(Optional.of(http));

        assertThatThrownBy(() -> ingest(5L, List.of(log("a")), "json"))
                .isInstanceOfSatisfying(IngestRejectedException.class, ex -> {
                    assertThat(ex.getStatus()).isEqualTo(HttpStatus.FORBIDDEN);
                    assertThat(ex.getErrorCode()).isEqualTo("API_KEY_NO_SOURCE");
                });
        verify(producer, never()).send(any());
    }

    @Test
    void answers503WhenKafkaDoesNotAcknowledge() {
        when(producer.send(any())).thenReturn(CompletableFuture.failedFuture(new IllegalStateException("down")));

        assertThatThrownBy(() -> ingest(5L, List.of(log("a")), "otlp"))
                .isInstanceOfSatisfying(IngestRejectedException.class, ex -> {
                    assertThat(ex.getStatus()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
                    assertThat(ex.getRetryAfterSeconds()).isEqualTo(5L);
                });
        verify(orchestrator, never()).recordPushed(any());
        verify(dailyLines).release(COUNTED);
    }

    @Test
    void answers429AndWritesNothingWhenTheDailyLinesAreUsedUp() {
        when(dailyLines.reserve(1L, 2)).thenReturn(new Reservation(false, 1L, 2, null, 3600));

        assertThatThrownBy(() -> ingest(5L, List.of(log("a"), log("b")), "json"))
                .isInstanceOfSatisfying(IngestRejectedException.class, ex -> {
                    assertThat(ex.getStatus()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
                    assertThat(ex.getErrorCode()).isEqualTo("QUOTA_EXCEEDED");
                    assertThat(ex.getRetryAfterSeconds()).isEqualTo(3600L);
                });
        verify(producer, never()).send(any());
        verify(dailyLines, never()).release(any());
    }

    @Test
    void keepsTheLinesCountedWhenKafkaAcknowledges() {
        ingest(5L, List.of(log("a")), "json");

        verify(dailyLines).reserve(1L, 1);
        verify(dailyLines, never()).release(any());
    }

    @Test
    void largeRecordReservesMultipleQuotaLinesWhileReturningRecordCount() {
        IngestService largeService = new IngestService(producer, sources, orchestrator, dailyLines, 3, 65_536, 1000);
        // 10_000 bytes + 19 label bytes (sourceId/5/ingest/json) = 10_019 -> 3 lines; plus 1 line for "ok" = 4.
        Reservation reserved = new Reservation(true, 1L, 4L, LocalDate.of(2026, 1, 1), 100);
        when(dailyLines.reserve(1L, 4L)).thenReturn(reserved);

        int accepted = TenantContext.runAs(1L, 2L,
                () -> largeService.ingest(5L, List.of(log("x".repeat(10_000)), log("ok")), "json", budget()));

        assertThat(accepted).isEqualTo(2);
        verify(dailyLines).reserve(1L, 4L);
        verify(dailyLines, never()).release(any());
    }

    @Test
    void releasesFullMultiLineReservationOnKafkaFailure() {
        IngestService largeService = new IngestService(producer, sources, orchestrator, dailyLines, 3, 65_536, 1000);
        Reservation multiLine = new Reservation(true, 1L, 3L, LocalDate.of(2026, 1, 1), 100);
        when(dailyLines.reserve(1L, 3L)).thenReturn(multiLine);
        when(producer.send(any())).thenReturn(CompletableFuture.failedFuture(new IllegalStateException("down")));

        assertThatThrownBy(() -> TenantContext.runAs(1L, 2L,
                () -> largeService.ingest(5L, List.of(log("x".repeat(10_000))), "json", budget())))
                .isInstanceOfSatisfying(IngestRejectedException.class,
                        ex -> assertThat(ex.getStatus()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE));

        verify(dailyLines).reserve(1L, 3L);
        verify(dailyLines).release(multiLine);
    }

    @Test
    void replacesTimestampsBefore1970OrMoreThanADayAheadWithNow() {
        Instant before = Instant.now();
        LogEventDto preEpoch = service.toEvent(http, recordWithTimestamp(Instant.parse("1969-12-31T23:59:59.999999999Z")), "json");
        LogEventDto minEpoch = service.toEvent(http, recordWithTimestamp(Instant.ofEpochMilli(Long.MIN_VALUE)), "json");
        LogEventDto post9999 = service.toEvent(http, recordWithTimestamp(Instant.parse("+10000-01-01T00:00:00Z")), "json");
        LogEventDto maxEpoch = service.toEvent(http, recordWithTimestamp(Instant.ofEpochMilli(Long.MAX_VALUE)), "json");
        LogEventDto ahead = service.toEvent(http, recordWithTimestamp(before.plus(Duration.ofDays(2))), "json");
        Instant after = Instant.now();

        for (LogEventDto event : List.of(preEpoch, minEpoch, post9999, maxEpoch, ahead)) {
            assertThat(event.getTimestamp()).isBetween(before, after);
        }

        Instant epochStart = Instant.EPOCH;
        Instant soon = before.plus(Duration.ofHours(23));
        assertThat(service.toEvent(http, recordWithTimestamp(epochStart), "json").getTimestamp()).isEqualTo(epochStart);
        assertThat(service.toEvent(http, recordWithTimestamp(soon), "json").getTimestamp()).isEqualTo(soon);
    }

    @Test
    void aSynchronousThrowGivesBackOnlyTheLinesOfTheUnsentRecords() {
        IngestService five = new IngestService(producer, sources, orchestrator, dailyLines, 5, 65_536, 1000);
        Reservation reserved = new Reservation(true, 1L, 9L, LocalDate.of(2026, 1, 1), 100);
        when(dailyLines.reserve(1L, 9L)).thenReturn(reserved);
        when(producer.send(any()))
                .thenReturn(CompletableFuture.completedFuture(null))
                .thenReturn(CompletableFuture.completedFuture(null))
                .thenThrow(new IllegalStateException("record too large"));
        // Lines per record: 1, 1, 3, 1, 3 = 9; the last three were not stored.
        List<PushedLog> records = List.of(
                log("a"), log("b"), log("x".repeat(10_000)), log("d"), log("y".repeat(10_000)));

        assertThatThrownBy(() -> TenantContext.runAs(1L, 2L, () -> five.ingest(5L, records, "json", budget())))
                .isInstanceOfSatisfying(IngestRejectedException.class,
                        ex -> assertThat(ex.getStatus()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE));

        verify(producer, times(3)).send(any());
        verify(dailyLines).release(new Reservation(true, 1L, 7L, LocalDate.of(2026, 1, 1), 100));
    }

    @Test
    void aSendStillPendingAtTheTimeoutStaysCounted() {
        IngestService impatient = new IngestService(producer, sources, orchestrator, dailyLines, 3, 65_536, 50);
        Reservation reserved = new Reservation(true, 1L, 5L, LocalDate.of(2026, 1, 1), 100);
        when(dailyLines.reserve(1L, 5L)).thenReturn(reserved);
        when(producer.send(any()))
                .thenReturn(CompletableFuture.completedFuture(null))
                .thenReturn(CompletableFuture.failedFuture(new IllegalStateException("down")))
                .thenReturn(new CompletableFuture<>());

        assertThatThrownBy(() -> TenantContext.runAs(1L, 2L, () -> impatient.ingest(
                5L, List.of(log("a"), log("x".repeat(10_000)), log("c")), "json", budget())))
                .isInstanceOfSatisfying(IngestRejectedException.class,
                        ex -> assertThat(ex.getStatus()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE));

        verify(dailyLines).release(new Reservation(true, 1L, 3L, LocalDate.of(2026, 1, 1), 100));
    }

    @Test
    void refusesARecordThatDoesNotFitIntoKafkaBeforeCountingIt() {
        IngestService large = new IngestService(producer, sources, orchestrator, dailyLines, 3, 65_536, 1000);
        String controls = "\u0001".repeat(65_536); // 6 bytes each in JSON, in message and raw_line
        PushedLog oversized = new PushedLog(
                null, Severity.ERROR, controls, controls, "orders", null, null, null, null, Map.of());

        assertThatThrownBy(() -> TenantContext.runAs(1L, 2L,
                () -> large.ingest(5L, List.of(log("ok"), oversized), "json", budget())))
                .isInstanceOfSatisfying(IngestRejectedException.class, ex -> {
                    assertThat(ex.getStatus()).isEqualTo(HttpStatus.CONTENT_TOO_LARGE);
                    assertThat(ex.getErrorCode()).isEqualTo("RECORD_TOO_LARGE");
                    assertThat(ex.getMessage()).contains("Record 1");
                });

        verify(dailyLines, never()).reserve(anyLong(), anyLong());
        verify(producer, never()).send(any());
    }

    @Test
    void acceptsALongRecordWhoseExactSizeFits() {
        IngestService large = new IngestService(producer, sources, orchestrator, dailyLines, 3, 65_536, 1000);
        String plain = "x".repeat(65_536); // over the cheap upper bound, under the exact one
        PushedLog record = new PushedLog(
                null, Severity.ERROR, plain, plain, "orders", null, null, null, null, Map.of());

        assertThat(TenantContext.<Integer>runAs(1L, 2L, () -> large.ingest(5L, List.of(record), "json", budget())))
                .isEqualTo(1);
    }

    @Test
    void cutsAttributeKeysTo255AndTheLastOfCollidingKeysWins() {
        String emoji = "\uD83D\uDE00";
        Map<String, String> attributes = new LinkedHashMap<>();
        attributes.put("k".repeat(300), "first");
        attributes.put("k".repeat(255) + "other", "last");
        attributes.put("s".repeat(254) + emoji, "split");
        PushedLog record = new PushedLog(
                null, Severity.ERROR, "msg", null, "orders", null, null, null, null, attributes);

        LogEventDto event = service.toEvent(http, record, "json");

        assertThat(event.getLabels()).containsEntry("k".repeat(255), "last").containsEntry("s".repeat(254), "split");
        assertThat(event.getLabels().keySet()).allMatch(key -> key.length() <= 255);
    }

    @Test
    void stopsCopyingASharedStackTraceOnceTheBudgetIsPassed() {
        IngestService full = new IngestService(producer, sources, orchestrator, dailyLines, 5000, 65_536, 1000);
        String shared = "s".repeat(200_000); // every record keeps its own 64 K of it
        List<PushedLog> records = Collections.nCopies(5_000, new PushedLog(
                null, Severity.ERROR, "boom", shared, "orders", null, null, null, null, Map.of()));
        ExpansionBudget budget = new ExpansionBudget(1_000_000);

        assertThatThrownBy(() -> TenantContext.runAs(1L, 2L, () -> full.ingest(5L, records, "otlp", budget)))
                .isInstanceOfSatisfying(IngestRejectedException.class, ex -> {
                    assertThat(ex.getStatus()).isEqualTo(HttpStatus.CONTENT_TOO_LARGE);
                    assertThat(ex.getErrorCode()).isEqualTo("PAYLOAD_TOO_LARGE");
                });

        verify(dailyLines, never()).reserve(anyLong(), anyLong());
        verify(producer, never()).send(any());
    }

    @Test
    void chargesRawLengthsSoASharedTextOfNulsIsRefused() {
        IngestService full = new IngestService(producer, sources, orchestrator, dailyLines, 5000, 65_536, 1000);
        String nuls = "\u0000".repeat(200_000); // nothing of it is kept
        List<PushedLog> records = Collections.nCopies(5_000, new PushedLog(
                null, Severity.ERROR, "boom", nuls, "orders", null, null, null, null, Map.of()));
        ExpansionBudget budget = new ExpansionBudget(1_000_000);

        assertThatThrownBy(() -> TenantContext.runAs(1L, 2L, () -> full.ingest(5L, records, "otlp", budget)))
                .isInstanceOfSatisfying(IngestRejectedException.class,
                        ex -> assertThat(ex.getErrorCode()).isEqualTo("PAYLOAD_TOO_LARGE"));

        verify(dailyLines, never()).reserve(anyLong(), anyLong());
    }

    @Test
    void startsNoFurtherSendOnceTheTimeoutHasPassed() {
        IngestService impatient = new IngestService(producer, sources, orchestrator, dailyLines, 3, 200, 50);
        Reservation reserved = new Reservation(true, 1L, 3L, LocalDate.of(2026, 1, 1), 100);
        when(dailyLines.reserve(1L, 3L)).thenReturn(reserved);
        when(producer.send(any())).thenAnswer(inv -> {
            Thread.sleep(80); // blocks, as a send without metadata or buffer space does
            return CompletableFuture.completedFuture(null);
        });

        assertThatThrownBy(() -> ingest(impatient, List.of(log("a"), log("b"), log("c"))))
                .isInstanceOfSatisfying(IngestRejectedException.class,
                        ex -> assertThat(ex.getStatus()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE));

        verify(producer, times(1)).send(any());
        verify(dailyLines).release(new Reservation(true, 1L, 2L, LocalDate.of(2026, 1, 1), 100));
    }

    private static int ingest(IngestService target, List<PushedLog> records) {
        return TenantContext.runAs(1L, 2L, () -> target.ingest(5L, records, "json", budget()));
    }

    @Test
    void acceptsALegitimateFullBatchWithinTheDefaultBudget() {
        IngestService full = new IngestService(producer, sources, orchestrator, dailyLines, 5000, 65_536, 1000);
        ScopeLogs.Builder scope = ScopeLogs.newBuilder();
        for (int i = 0; i < 5_000; i++) {
            scope.addLogRecords(LogRecord.newBuilder().setBody(AnyValue.newBuilder().setStringValue("m".repeat(1024))));
        }
        Resource.Builder resource = Resource.newBuilder();
        for (int i = 0; i < 20; i++) {
            resource.addAttributes(KeyValue.newBuilder().setKey("resource.attr." + i)
                    .setValue(AnyValue.newBuilder().setStringValue("v".repeat(50))));
        }
        byte[] body = ExportLogsServiceRequest.newBuilder()
                .addResourceLogs(ResourceLogs.newBuilder().setResource(resource).addScopeLogs(scope))
                .build().toByteArray();
        ExpansionBudget budget = budget();
        when(dailyLines.reserve(anyLong(), anyLong())).thenReturn(COUNTED);

        List<PushedLog> records = new OtlpLogDecoder(new ObjectMapper(), 5000).decodeProtobuf(body, budget);

        assertThat(TenantContext.<Integer>runAs(1L, 2L, () -> full.ingest(5L, records, "otlp", budget)))
                .isEqualTo(5_000);
    }

    @Test
    void theCheapSizeBoundIsNeverBelowTheSerialisedEvent() {
        String worst = "\u0001\uD800x\uDC00\uD83D\uDE00\"\\\u20AC".repeat(50);
        Map<String, String> labels = new LinkedHashMap<>();
        for (int i = 0; i < 32; i++) {
            labels.put(i + worst, worst);
        }
        LogEventDto event = LogEventDto.builder()
                .id(UUID.randomUUID().toString()).workspaceId(Long.MAX_VALUE).projectId(Long.MAX_VALUE)
                .source(worst).cluster(worst).namespace(worst).podName(worst).containerName(worst)
                .nodeName(worst).serviceName(worst).severity(Severity.CRITICAL).message(worst).rawLine(worst)
                .timestamp(Instant.parse("2026-12-23T12:34:56.123456789Z")).labels(labels)
                .build();

        try (JacksonJsonSerializer<LogEventDto> serializer = new JacksonJsonSerializer<>()) {
            assertThat((long) serializer.serialize("log-raw", event).length)
                    .isLessThanOrEqualTo(EventSizeLimit.upperBound(event));
        }
    }

    private static PushedLog recordWithTimestamp(Instant timestamp) {
        return new PushedLog(timestamp, Severity.INFO, "msg", null, "orders", null, null, null, null, Map.of());
    }

    @Test
    void parsesCommonSeverityNames() {
        assertThat(IngestService.parseSeverity("warning")).isEqualTo(Severity.WARN);
        assertThat(IngestService.parseSeverity("FATAL")).isEqualTo(Severity.CRITICAL);
        assertThat(IngestService.parseSeverity("severe")).isEqualTo(Severity.ERROR);
        assertThat(IngestService.parseSeverity("loud")).isNull();
        assertThat(IngestService.parseSeverity(null)).isNull();
    }
}
