package com.faultlens.api.ingest;

import com.faultlens.collector.kafka.LogEventProducer;
import com.faultlens.collector.model.LogSource;
import com.faultlens.collector.repository.LogSourceRepository;
import com.faultlens.collector.service.CollectorOrchestrator;
import com.faultlens.common.dto.LogEventDto;
import com.faultlens.common.enums.LogSourceType;
import com.faultlens.common.enums.Severity;
import com.faultlens.common.tenant.DailyLineQuota;
import com.faultlens.common.tenant.DailyLineQuota.Reservation;
import com.faultlens.common.tenant.QuotaLines;
import com.faultlens.common.tenant.TenantContext;
import com.faultlens.common.text.LogTextSanitizer;
import com.faultlens.common.text.LogTimestamps;
import io.micrometer.core.instrument.Metrics;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

/**
 * Turns pushed log records into {@code log-raw} events (P10 / 1.2), the same topic the collector
 * writes to, so parsing, grouping, alarms and analysis work unchanged.
 *
 * <p>A request is all or nothing: it is checked as a whole (source, record count, message size)
 * and answered only after Kafka acknowledged every record; if that does not happen in time the
 * client gets 503 + Retry-After and should resend (duplicates are possible on a retry, losses
 * are not).
 *
 * <p>P11 / 22: after the checks and before Kafka the request reserves its lines in the workspace's
 * daily quota. Over the limit the whole request is {@code 429 QUOTA_EXCEEDED} and nothing is counted.
 * When Kafka does not acknowledge, the lines of events whose send failed or never started are given
 * back; a send still pending may yet be delivered, so it stays counted.
 */
@Slf4j
@Service
public class IngestService {
    /** Attributes copied into the event labels at most (the rest is dropped). */
    static final int MAX_ATTRIBUTES = 32;
    static final int MAX_ATTRIBUTE_VALUE = 1_000;

    private final LogEventProducer producer;
    private final LogSourceRepository sources;
    private final CollectorOrchestrator orchestrator;
    private final DailyLineQuota dailyLines;
    private final EventSizeLimit sizeLimit = new EventSizeLimit();
    private final int maxRecords;
    private final int maxMessageChars;
    private final long kafkaTimeoutMs;

    public IngestService(LogEventProducer producer, LogSourceRepository sources, CollectorOrchestrator orchestrator,
                         DailyLineQuota dailyLines,
                         @Value("${faultlens.ingest.max-records:5000}") int maxRecords,
                         @Value("${faultlens.ingest.max-message-chars:65536}") int maxMessageChars,
                         @Value("${faultlens.ingest.kafka-timeout-ms:5000}") long kafkaTimeoutMs) {
        this.producer = producer;
        this.sources = sources;
        this.orchestrator = orchestrator;
        this.dailyLines = dailyLines;
        this.maxRecords = maxRecords;
        this.maxMessageChars = maxMessageChars;
        this.kafkaTimeoutMs = kafkaTimeoutMs;
    }

    /**
     * Publishes the records of one request under the key's source.
     *
     * @param format "json" or "otlp" (metrics label)
     * @param budget the request's, already charged by its decoder
     * @return number of records accepted
     */
    int ingest(Long sourceId, List<PushedLog> records, String format, ExpansionBudget budget) {
        LogSource source = requirePushSource(sourceId);
        if (records.isEmpty()) {
            return 0;
        }
        if (records.size() > maxRecords) {
            reject(sourceId, format, records.size());
            throw IngestRejectedException.tooManyRecords(maxRecords);
        }

        List<LogEventDto> events = new ArrayList<>(records.size());
        long quotaLines = 0;
        for (int i = 0; i < records.size(); i++) {
            PushedLog record = records.get(i);
            // Raw lengths before cleaning, which scans and copies a text however little of it is kept.
            long rawChars = rawLength(record);
            charge(budget, rawChars, sourceId, format, records.size());
            String cleanedMessage = LogTextSanitizer.stripNul(record.message());
            if (cleanedMessage == null || cleanedMessage.isBlank()) {
                reject(sourceId, format, records.size());
                throw new IngestRejectedException(HttpStatus.BAD_REQUEST, "INVALID_LOG_RECORD",
                        "Record " + i + " has no message");
            }
            LogEventDto event = toEvent(source, record, format);
            if (!sizeLimit.fits(event)) {
                reject(sourceId, format, records.size());
                throw new IngestRejectedException(HttpStatus.CONTENT_TOO_LARGE, "RECORD_TOO_LARGE",
                        "Record " + i + " is too large to be queued");
            }
            long bytes = QuotaLines.bytesOf(event);
            // Only what the event measures beyond the raw text, so nothing is charged twice.
            charge(budget, Math.max(0, bytes - rawChars), sourceId, format, records.size());
            events.add(event);
            quotaLines += QuotaLines.ofBytes(bytes);
        }

        Reservation reservation = dailyLines.reserve(source.getWorkspaceId(), quotaLines);
        if (!reservation.accepted()) {
            reject(sourceId, format, records.size());
            throw new IngestRejectedException(HttpStatus.TOO_MANY_REQUESTS, DailyLineQuota.CODE,
                    "This workspace has used up its daily log line limit; it counts again after midnight UTC",
                    reservation.retryAfterSeconds(), null);
        }
        List<CompletableFuture<?>> sends = new ArrayList<>(events.size());
        try {
            // A synchronous throw leaves this and the later events unsent, as does a send that blocked
            // until the timeout had passed.
            long started = System.nanoTime();
            for (LogEventDto event : events) {
                if (System.nanoTime() - started >= TimeUnit.MILLISECONDS.toNanos(kafkaTimeoutMs)) {
                    throw new TimeoutException("Sending took longer than " + kafkaTimeoutMs + " ms");
                }
                sends.add(producer.send(event));
            }
            CompletableFuture.allOf(sends.toArray(CompletableFuture[]::new))
                    .get(kafkaTimeoutMs, TimeUnit.MILLISECONDS);
        } catch (InterruptedException ex) {
            // Before the flag is set again: the Redis call would not wait on an interrupted thread.
            releaseUnstored(reservation, events, sends);
            Thread.currentThread().interrupt();
            throw unavailable(sourceId, format, records.size(), ex);
        } catch (Exception ex) {
            releaseUnstored(reservation, events, sends);
            throw unavailable(sourceId, format, records.size(), ex);
        }

        orchestrator.recordPushed(source);
        Metrics.counter("faultlens.ingest.records", "source", sourceId.toString(), "format", format,
                "result", "accepted").increment(records.size());
        return records.size();
    }

    /**
     * Gives back the lines of the events whose send failed or never started. A future that failed
     * with a timeout can still have been written; its lines are given back too.
     *
     * @param sends the futures of the first {@code sends.size()} events
     */
    private void releaseUnstored(Reservation reservation, List<LogEventDto> events,
                                 List<CompletableFuture<?>> sends) {
        long lines = 0;
        for (int i = 0; i < events.size(); i++) {
            if (i >= sends.size() || sends.get(i).isCompletedExceptionally()) {
                lines += QuotaLines.of(events.get(i));
            }
        }
        if (lines > 0) {
            dailyLines.release(new Reservation(true, reservation.workspaceId(), lines, reservation.day(),
                    reservation.retryAfterSeconds()));
        }
    }

    private LogSource requirePushSource(Long sourceId) {
        if (sourceId == null) {
            throw new IngestRejectedException(HttpStatus.FORBIDDEN, "API_KEY_NO_SOURCE",
                    "This API key is not bound to an HTTP source (it may have been deleted)");
        }
        // The tenant of the request is the key's project: a source of another one is as good as gone.
        LogSource source = sources.findByIdAndProjectId(sourceId, TenantContext.requireProjectId())
                .orElseThrow(() -> new IngestRejectedException(
                        HttpStatus.FORBIDDEN, "API_KEY_NO_SOURCE", "The source of this API key no longer exists"));
        if (source.getType() != LogSourceType.HTTP) {
            throw new IngestRejectedException(HttpStatus.FORBIDDEN, "API_KEY_NO_SOURCE",
                    "The source of this API key is not an HTTP source");
        }
        if (!source.isEnabled()) {
            throw new IngestRejectedException(HttpStatus.CONFLICT, "SOURCE_DISABLED",
                    "The source is disabled; enable it to accept logs");
        }
        return source;
    }

    LogEventDto toEvent(LogSource source, PushedLog record, String format) {
        String message = LogTextSanitizer.truncateWithEllipsis(
                LogTextSanitizer.stripNul(record.message()).strip(), maxMessageChars);
        String cleanedStackTrace = LogTextSanitizer.stripNul(record.stackTrace());
        String stackTrace = cleanedStackTrace == null || cleanedStackTrace.isBlank()
                ? null : LogTextSanitizer.truncateWithEllipsis(cleanedStackTrace.strip(), maxMessageChars);
        // The processor finds stack traces in the message text (JavaStackTraceParser).
        String text = stackTrace == null ? message : message + "\n" + stackTrace;

        Map<String, String> labels = new HashMap<>();
        if (record.attributes() != null) {
            record.attributes().entrySet().stream()
                    .filter(e -> e.getKey() != null && e.getValue() != null)
                    .limit(MAX_ATTRIBUTES)
                    .forEach(e -> labels.put(
                            LogTextSanitizer.sanitizeMetadata(e.getKey()),
                            LogTextSanitizer.truncateWithEllipsis(
                                    LogTextSanitizer.stripNul(e.getValue()), MAX_ATTRIBUTE_VALUE)));
        }
        // Set last: the client cannot pick another source or fake a stream.
        labels.remove("stream");
        labels.put("sourceId", source.getId().toString());
        labels.put("ingest", format);

        return LogEventDto.builder()
                .id(UUID.randomUUID().toString())
                .workspaceId(source.getWorkspaceId())
                .projectId(source.getProjectId())
                .source(LogTextSanitizer.stripNul(source.getName()))
                .timestamp(LogTimestamps.normalize(record.timestamp()))
                .severity(record.severity())
                .message(text)
                .rawLine(text)
                .serviceName(LogTextSanitizer.sanitizeMetadata(record.serviceName()))
                .namespace(LogTextSanitizer.sanitizeMetadata(record.namespace()))
                .podName(LogTextSanitizer.sanitizeMetadata(record.podName()))
                .containerName(LogTextSanitizer.sanitizeMetadata(record.containerName()))
                .cluster(LogTextSanitizer.sanitizeMetadata(record.cluster()))
                .labels(labels)
                .build();
    }

    /** Maps common severity names (also syslog / log4j spellings); null if unknown. */
    public static Severity parseSeverity(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        return switch (value.trim().toUpperCase(Locale.ROOT)) {
            case "TRACE", "FINEST", "FINER" -> Severity.TRACE;
            case "DEBUG", "FINE", "CONFIG" -> Severity.DEBUG;
            case "INFO", "INFORMATION", "NOTICE" -> Severity.INFO;
            case "WARN", "WARNING" -> Severity.WARN;
            case "ERROR", "ERR", "SEVERE" -> Severity.ERROR;
            case "CRITICAL", "CRIT", "FATAL", "ALERT", "EMERG", "EMERGENCY" -> Severity.CRITICAL;
            default -> null;
        };
    }

    private static long rawLength(PushedLog record) {
        long chars = length(record.message()) + length(record.stackTrace()) + length(record.serviceName())
                + length(record.namespace()) + length(record.podName()) + length(record.containerName())
                + length(record.cluster());
        if (record.attributes() != null) {
            for (Map.Entry<String, String> attribute : record.attributes().entrySet()) {
                chars += length(attribute.getKey()) + length(attribute.getValue());
            }
        }
        return chars;
    }

    private static long length(String value) {
        return value == null ? 0 : value.length();
    }

    private static void charge(ExpansionBudget budget, long bytes, Long sourceId, String format, int count) {
        if (!budget.tryCharge(bytes)) {
            reject(sourceId, format, count);
            throw budget.exceeded();
        }
    }

    private IngestRejectedException unavailable(Long sourceId, String format, int count, Exception cause) {
        log.warn("Ingest for source {} could not be written to Kafka in {} ms", sourceId, kafkaTimeoutMs, cause);
        reject(sourceId, format, count);
        return new IngestRejectedException(HttpStatus.SERVICE_UNAVAILABLE, "INGEST_UNAVAILABLE",
                "Logs could not be queued right now; retry later", 5L, cause);
    }

    private static void reject(Long sourceId, String format, int count) {
        Metrics.counter("faultlens.ingest.records", "source", String.valueOf(sourceId), "format", format,
                "result", "rejected").increment(count);
    }
}
