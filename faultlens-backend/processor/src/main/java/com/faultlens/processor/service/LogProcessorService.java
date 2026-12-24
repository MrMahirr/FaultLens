package com.faultlens.processor.service;

import com.faultlens.common.dto.LogEntryDto;
import com.faultlens.common.dto.LogEventDto;
import com.faultlens.common.enums.Severity;
import com.faultlens.common.tenant.TenantContext;
import com.faultlens.common.text.LogTextSanitizer;
import com.faultlens.common.text.LogTimestamps;
import com.faultlens.processor.classifier.SeverityClassifier;
import com.faultlens.processor.event.LogProcessedEvent;
import com.faultlens.processor.model.LogEntry;
import com.faultlens.processor.parser.ParsedLog;
import com.faultlens.processor.parser.PatternRegistry;
import com.faultlens.processor.repository.LogEntryRepository;
import io.micrometer.core.instrument.Metrics;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.core.Ordered;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@Service
@Transactional
public class LogProcessorService {
    private final PatternRegistry patternRegistry;
    private final SeverityClassifier severityClassifier;
    private final LogGroupingService groupingService;
    private final LogEntryRepository entryRepository;
    private final ApplicationEventPublisher eventPublisher;
    private static final Logger log = LoggerFactory.getLogger(LogProcessorService.class);

    public LogProcessorService(
            PatternRegistry patternRegistry,
            SeverityClassifier severityClassifier,
            LogGroupingService groupingService,
            LogEntryRepository entryRepository,
            ApplicationEventPublisher eventPublisher) {
        this.patternRegistry = patternRegistry;
        this.severityClassifier = severityClassifier;
        this.groupingService = groupingService;
        this.entryRepository = entryRepository;
        this.eventPublisher = eventPublisher;
    }

    /** Processes one project attempt and returns parse failures for post-commit DLQ handling. */
    public BatchResult processBatchAttempt(List<LogEventDto> events) {
        return processBatchAttempt(events, null);
    }

    /**
     * Processes a project attempt and records its committed result before other after-commit
     * callbacks run, so a listener failure cannot make the caller retry already committed rows.
     */
    public BatchResult processBatchAttempt(List<LogEventDto> events, AttemptCompletion completion) {
        TenantContext.requireProjectId();
        if (completion != null && TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public int getOrder() {
                    return Ordered.HIGHEST_PRECEDENCE;
                }

                @Override
                public void afterCommit() {
                    completion.markCommitted();
                }
            });
        }
        // Parse and classify first; malformed events are returned to the caller for post-commit DLQ delivery.
        List<PendingLogEntry> pendingEntries = new ArrayList<>();
        List<LogEventDto> invalidEvents = new ArrayList<>();
        for (LogEventDto event : events) {
            try {
                pendingEntries.add(toPendingEntry(event));
            } catch (Exception | StackOverflowError ex) {
                log.error("Failed to parse event id={} source={} project={} ({}); marking it for post-commit DLQ delivery",
                        event == null ? null : event.getId(),
                        event == null ? null : event.getSource(),
                        event == null ? null : event.getProjectId(),
                        describeFailure(ex));
                invalidEvents.add(event);
            }
        }

        if (pendingEntries.isEmpty()) {
            return completeAttempt(new BatchResult(List.of(), invalidEvents), completion);
        }

        // 2. One upsert per distinct group, in a deadlock-free order.
        LogGroupingService.GroupingResult grouping = groupingService.groupAll(pendingEntries.stream()
                .map(PendingLogEntry::candidate)
                .toList());
        Map<String, Long> groupIds = grouping.groupIds();
        for (PendingLogEntry pending : pendingEntries) {
            pending.entry().setGroupId(groupIds.get(pending.fingerprint()));
        }

        List<LogEntry> savedEntries = entryRepository.saveAll(pendingEntries.stream()
                .map(PendingLogEntry::entry)
                .toList());
        List<LogEntryDto> dtos = new ArrayList<>(savedEntries.size());
        List<LogEntryDto> toPublish = new ArrayList<>();
        List<LogEntryDto> toErrorQueue = new ArrayList<>();

        for (int i = 0; i < savedEntries.size(); i++) {
            PendingLogEntry pending = pendingEntries.get(i);
            LogEntryDto dto = toDto(savedEntries.get(i), pending.event(), pending.parsed());
            dtos.add(dto);
            // Entries of IGNORED groups are stored and streamed, but not analysed: the analysis
            // path (log-errors -> analyzer -> AnalysisEventListener) raises alarms too (P10 / 2.1).
            boolean muted = dto.getGroupId() != null && grouping.mutedGroupIds().contains(dto.getGroupId());
            if (!muted && (dto.getSeverity() == Severity.ERROR || dto.getSeverity() == Severity.CRITICAL)) {
                toErrorQueue.add(dto);
            }
            toPublish.add(dto);
        }

        countIngested(savedEntries);

        // Publish event so listeners can dispatch (e.g. Kafka, WebSocket) after commit
        eventPublisher.publishEvent(new LogProcessedEvent(toErrorQueue, toPublish, grouping.mutedGroupIds()));

        return completeAttempt(new BatchResult(dtos, invalidEvents), completion);
    }

    private static BatchResult completeAttempt(BatchResult result, AttemptCompletion completion) {
        if (completion != null) {
            completion.setResult(result);
        }
        return result;
    }

    /** {@code faultlens_logs_ingested_total{source,severity}} (P08), one increment per pair per batch. */
    private static void countIngested(List<LogEntry> entries) {
        Map<String, Map<Severity, Long>> counts = new HashMap<>();
        for (LogEntry entry : entries) {
            counts.computeIfAbsent(entry.getSourceId() == null ? "none" : entry.getSourceId().toString(),
                            key -> new EnumMap<>(Severity.class))
                    .merge(entry.getSeverity(), 1L, Long::sum);
        }
        counts.forEach((source, bySeverity) -> bySeverity.forEach((severity, count) ->
                Metrics.counter("faultlens.logs.ingested",
                        "source", source, "severity", severity.name()).increment(count)));
    }

    private PendingLogEntry toPendingEntry(LogEventDto event) {
        // Strip NUL bytes and bound VARCHAR(255) metadata fields for every path (SSH, file,
        // Docker, Kubernetes, HTTP/OTLP ingest, and any pre-existing Kafka records).
        LogTextSanitizer.sanitizeEvent(event);
        ParsedLog parsed = patternRegistry.selectParser(event).parse(event);
        Severity severity = severityClassifier.classify(event, parsed);
        Instant timestamp = LogTimestamps.normalize(event.getTimestamp());
        Long sourceId = extractSourceId(event);
        String fingerprint = groupingService.fingerprint(parsed.parsedMessage(), parsed.stackTrace(), severity);
        LogGroupingService.GroupCandidate candidate = new LogGroupingService.GroupCandidate(
                parsed.parsedMessage(), parsed.stackTrace(), severity, sourceId, timestamp, fingerprint);
        LogEntry entry = LogEntry.builder()
                .workspaceId(TenantContext.current().workspaceId())
                .projectId(TenantContext.requireProjectId())
                .sourceId(sourceId)
                .severity(severity)
                .message(parsed.parsedMessage() == null ? event.getMessage() : parsed.parsedMessage())
                .parsedMessage(parsed.parsedMessage())
                .stackTrace(parsed.stackTrace())
                .rawLine(event.getRawLine())
                .namespace(event.getNamespace())
                .podName(event.getPodName())
                .containerName(event.getContainerName())
                .serviceName(event.getServiceName())
                .cluster(event.getCluster())
                .timestamp(timestamp)
                .build();
        return new PendingLogEntry(event, parsed, entry, candidate, fingerprint);
    }

    /**
     * Converts a stored log entry to DTO.
     */
    public LogEntryDto toDto(LogEntry entry, LogEventDto event, ParsedLog parsed) {
        return LogEntryDto.builder()
                .id(entry.getId())
                .sourceId(entry.getSourceId())
                .groupId(entry.getGroupId())
                .cluster(entry.getCluster())
                .namespace(entry.getNamespace())
                .podName(entry.getPodName())
                .containerName(entry.getContainerName())
                .serviceName(entry.getServiceName())
                .severity(entry.getSeverity())
                .message(entry.getMessage())
                .timestamp(entry.getTimestamp())
                .stackTrace(entry.getStackTrace())
                .parsedMessage(parsed.parsedMessage())
                .build();
    }

    private static final int MAX_FAILURE_MESSAGE_CHARS = 200;
    private static final int MAX_FAILURE_FRAMES = 4;

    static String describeFailure(Throwable ex) {
        StringBuilder out = new StringBuilder(ex.getClass().getSimpleName());
        String message = ex.getMessage();
        if (message != null && !message.isBlank()) {
            out.append(": ");
            if (message.length() <= MAX_FAILURE_MESSAGE_CHARS) {
                out.append(message);
            } else {
                out.append(message, 0, MAX_FAILURE_MESSAGE_CHARS).append("...");
            }
        }
        StackTraceElement[] frames = ex.getStackTrace();
        if (frames != null && frames.length > 0) {
            int count = Math.min(frames.length, MAX_FAILURE_FRAMES);
            out.append(" [");
            for (int i = 0; i < count; i++) {
                if (i > 0) {
                    out.append(", ");
                }
                StackTraceElement frame = frames[i];
                out.append(frame.getClassName()).append('.').append(frame.getMethodName())
                        .append(':').append(frame.getLineNumber());
            }
            out.append(']');
        }
        return out.toString();
    }

    private Long extractSourceId(LogEventDto event) {
        if (event.getLabels() == null || !event.getLabels().containsKey("sourceId")) {
            return null;
        }
        try {
            return Long.valueOf(event.getLabels().get("sourceId"));
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private record PendingLogEntry(LogEventDto event, ParsedLog parsed, LogEntry entry,
                                   LogGroupingService.GroupCandidate candidate, String fingerprint) {
    }

    public record BatchResult(List<LogEntryDto> entries, List<LogEventDto> invalidEvents) {
    }

    public static final class AttemptCompletion {
        private BatchResult result;
        private boolean committed;

        public BatchResult result() {
            return result;
        }

        public boolean committed() {
            return committed;
        }

        private void setResult(BatchResult result) {
            this.result = result;
        }

        private void markCommitted() {
            committed = true;
        }
    }
}
