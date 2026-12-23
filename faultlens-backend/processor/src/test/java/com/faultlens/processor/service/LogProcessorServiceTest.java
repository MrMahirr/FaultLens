package com.faultlens.processor.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import com.faultlens.common.dto.LogEntryDto;
import com.faultlens.common.dto.LogEventDto;
import com.faultlens.common.enums.Severity;
import com.faultlens.common.tenant.TenantContext;
import com.faultlens.processor.classifier.SeverityClassifier;
import com.faultlens.processor.parser.PatternRegistry;
import com.faultlens.processor.event.LogProcessedEvent;
import org.springframework.context.ApplicationEventPublisher;
import com.faultlens.processor.model.LogEntry;
import com.faultlens.processor.parser.LogParser;
import com.faultlens.processor.parser.ParsedLog;
import com.faultlens.processor.repository.LogEntryRepository;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class LogProcessorServiceTest {
    private PatternRegistry patternRegistry;
    private SeverityClassifier severityClassifier;
    private LogGroupingService groupingService;
    private LogEntryRepository entryRepository;
    private ApplicationEventPublisher eventPublisher;
    private LogProcessorService service;

    @BeforeEach
    void setUp() {
        patternRegistry = mock(PatternRegistry.class);
        severityClassifier = mock(SeverityClassifier.class);
        groupingService = mock(LogGroupingService.class);
        entryRepository = mock(LogEntryRepository.class);
        eventPublisher = mock(ApplicationEventPublisher.class);

        service = new LogProcessorService(
                patternRegistry,
                severityClassifier,
                groupingService,
                entryRepository,
                eventPublisher
        );
    }

    @Test
    void processSuccessfullyParsesGroupsPersistsAndPublishes() {
        LogEventDto event = new LogEventDto();
        event.setMessage("Test message");
        event.setTimestamp(Instant.now());
        event.setLabels(Map.of("sourceId", "123"));

        LogParser mockParser = mock(LogParser.class);
        ParsedLog parsedLog = new ParsedLog("Test message", null, Severity.ERROR, Map.of());
        when(patternRegistry.selectParser(event)).thenReturn(mockParser);
        when(mockParser.parse(event)).thenReturn(parsedLog);

        when(severityClassifier.classify(eq(event), eq(parsedLog))).thenReturn(Severity.ERROR);

        when(groupingService.fingerprint(any(), any(), any())).thenReturn("fp");
        when(groupingService.groupAll(anyCollection())).thenReturn(new LogGroupingService.GroupingResult(Map.of("fp", 456L), java.util.Set.of()));

        LogEntry entry = LogEntry.builder()
                .id(789L)
                .severity(Severity.ERROR)
                .message("Test message")
                .sourceId(123L)
                .groupId(456L)
                .build();
        when(entryRepository.saveAll(anyList())).thenReturn(List.of(entry));

        LogEntryDto result = TenantContext.runAs(1L, 1L, () -> single(service.processBatchAttempt(List.of(event))));

        assertThat(result).isNotNull();
        assertThat(result.getId()).isEqualTo(789L);
        assertThat(result.getSeverity()).isEqualTo(Severity.ERROR);
        assertThat(result.getGroupId()).isEqualTo(456L);

        verify(eventPublisher).publishEvent(any(LogProcessedEvent.class));
        @SuppressWarnings("unchecked")
        org.mockito.ArgumentCaptor<List<LogEntry>> saved = org.mockito.ArgumentCaptor.forClass(List.class);
        verify(entryRepository).saveAll(saved.capture());
        // the group id from the batch upsert is put on the entry before it is stored
        assertThat(saved.getValue()).extracting(LogEntry::getGroupId).containsExactly(456L);
    }

    @Test
    void processInfoLogDoesNotSendToKafkaErrorTopic() {
        LogEventDto event = new LogEventDto();
        event.setMessage("Info level message");

        LogParser mockParser = mock(LogParser.class);
        ParsedLog parsedLog = new ParsedLog("Info level message", null, Severity.INFO, Map.of());
        when(patternRegistry.selectParser(event)).thenReturn(mockParser);
        when(mockParser.parse(event)).thenReturn(parsedLog);

        when(severityClassifier.classify(eq(event), eq(parsedLog))).thenReturn(Severity.INFO);

        when(groupingService.fingerprint(any(), any(), any())).thenReturn("fp");
        when(groupingService.groupAll(anyCollection())).thenReturn(new LogGroupingService.GroupingResult(Map.of("fp", 456L), java.util.Set.of()));

        LogEntry entry = LogEntry.builder()
                .id(789L)
                .severity(Severity.INFO)
                .message("Info level message")
                .groupId(456L)
                .build();
        when(entryRepository.saveAll(anyList())).thenReturn(List.of(entry));

        LogEntryDto result = TenantContext.runAs(1L, 1L, () -> single(service.processBatchAttempt(List.of(event))));

        assertThat(result.getSeverity()).isEqualTo(Severity.INFO);
        verify(eventPublisher).publishEvent(any(LogProcessedEvent.class));
    }

    @Test
    void errorsOfIgnoredGroupsAreNotSentForAnalysis() {
        LogEventDto event = new LogEventDto();
        event.setMessage("boom");

        LogParser mockParser = mock(LogParser.class);
        ParsedLog parsedLog = new ParsedLog("boom", null, Severity.ERROR, Map.of());
        when(patternRegistry.selectParser(event)).thenReturn(mockParser);
        when(mockParser.parse(event)).thenReturn(parsedLog);
        when(severityClassifier.classify(eq(event), eq(parsedLog))).thenReturn(Severity.ERROR);
        when(groupingService.fingerprint(any(), any(), any())).thenReturn("fp");
        // Group 456 is IGNORED: the analyzer would raise an alarm for it (AnalysisEventListener).
        when(groupingService.groupAll(anyCollection()))
                .thenReturn(new LogGroupingService.GroupingResult(Map.of("fp", 456L), java.util.Set.of(456L)));
        when(entryRepository.saveAll(anyList())).thenReturn(List.of(LogEntry.builder()
                .id(789L).severity(Severity.ERROR).message("boom").groupId(456L).build()));

        TenantContext.runAs(1L, 1L, () -> single(service.processBatchAttempt(List.of(event))));

        org.mockito.ArgumentCaptor<LogProcessedEvent> published = org.mockito.ArgumentCaptor.forClass(LogProcessedEvent.class);
        verify(eventPublisher).publishEvent(published.capture());
        assertThat(published.getValue().toErrorQueue()).isEmpty();
        assertThat(published.getValue().toPublish()).hasSize(1);
        assertThat(published.getValue().mutedGroupIds()).containsExactly(456L);
    }

    @Test
    void parseFailureIsReturnedForDlqAfterTheProjectAttemptAndIsNotSentInsideIt() {
        LogEventDto event = new LogEventDto();
        event.setMessage("unparseable");
        when(patternRegistry.selectParser(event)).thenThrow(new IllegalArgumentException("invalid event"));

        LogProcessorService.BatchResult result = TenantContext.runAs(1L, 1L,
                () -> service.processBatchAttempt(List.of(event)));

        assertThat(result.invalidEvents()).containsExactly(event);
    }

    @Test
    void stackOverflowFromParserMarksOnlyThatEventInvalidAndStoresOthers() {
        LogEventDto bad = LogEventDto.builder().id("bad-1").source("ssh").message("x".repeat(20_000)).build();
        LogEventDto good = LogEventDto.builder().id("good-1").source("ssh").message("healthy line").build();

        LogParser throwingParser = mock(LogParser.class);
        LogParser workingParser = mock(LogParser.class);
        ParsedLog parsedGood = new ParsedLog("healthy line", null, Severity.INFO, Map.of());
        when(patternRegistry.selectParser(bad)).thenReturn(throwingParser);
        when(throwingParser.parse(bad)).thenThrow(new StackOverflowError("deep regex"));
        when(patternRegistry.selectParser(good)).thenReturn(workingParser);
        when(workingParser.parse(good)).thenReturn(parsedGood);
        when(severityClassifier.classify(good, parsedGood)).thenReturn(Severity.INFO);
        when(groupingService.fingerprint("healthy line", null, Severity.INFO)).thenReturn("fp-good");
        when(groupingService.groupAll(anyCollection()))
                .thenReturn(new LogGroupingService.GroupingResult(Map.of("fp-good", 77L), java.util.Set.of()));
        when(entryRepository.saveAll(anyList())).thenReturn(List.of(LogEntry.builder()
                .id(500L).severity(Severity.INFO).message("healthy line").groupId(77L).build()));

        LogProcessorService.BatchResult result = TenantContext.runAs(1L, 1L,
                () -> service.processBatchAttempt(List.of(bad, good)));

        assertThat(result.invalidEvents()).containsExactly(bad);
        assertThat(result.entries()).extracting(LogEntryDto::getMessage).containsExactly("healthy line");
        verify(groupingService, times(1)).fingerprint("healthy line", null, Severity.INFO);
        @SuppressWarnings("unchecked")
        org.mockito.ArgumentCaptor<java.util.Collection<LogGroupingService.GroupCandidate>> candidates =
                org.mockito.ArgumentCaptor.forClass(java.util.Collection.class);
        verify(groupingService).groupAll(candidates.capture());
        assertThat(candidates.getValue()).extracting(LogGroupingService.GroupCandidate::fingerprint)
                .containsExactly("fp-good");
    }

    @Test
    void otherErrorsAreNotSwallowed() {
        LogEventDto event = LogEventDto.builder().id("oom-1").message("boom").build();
        when(patternRegistry.selectParser(event)).thenThrow(new OutOfMemoryError("heap"));

        assertThatThrownBy(() -> TenantContext.runAs(1L, 1L, () -> service.processBatchAttempt(List.of(event))))
                .isInstanceOf(OutOfMemoryError.class);
    }

    @Test
    void describeFailureIncludesFirstFourStackFramesAndBoundsMessage() {
        IllegalStateException ex = new IllegalStateException("x".repeat(250));
        ex.setStackTrace(new StackTraceElement[] {
                new StackTraceElement("com.faultlens.processor.parser.AlphaParser", "parse", "AlphaParser.java", 11),
                new StackTraceElement("com.faultlens.processor.parser.BetaParser", "match", "BetaParser.java", 22),
                new StackTraceElement("com.faultlens.processor.service.LogProcessorService", "toPendingEntry",
                        "LogProcessorService.java", 33),
                new StackTraceElement("com.faultlens.processor.service.LogProcessorService", "processBatchAttempt",
                        "LogProcessorService.java", 44),
                new StackTraceElement("com.faultlens.processor.service.ShouldBeOmitted", "hidden",
                        "ShouldBeOmitted.java", 55)
        });

        String summary = LogProcessorService.describeFailure(ex);

        assertThat(summary)
                .startsWith("IllegalStateException: " + "x".repeat(200) + "...")
                .contains("com.faultlens.processor.parser.AlphaParser.parse:11")
                .contains("com.faultlens.processor.parser.BetaParser.match:22")
                .contains("com.faultlens.processor.service.LogProcessorService.toPendingEntry:33")
                .contains("com.faultlens.processor.service.LogProcessorService.processBatchAttempt:44")
                .doesNotContain("ShouldBeOmitted");
    }

    @Test
    void sanitizesNulCharactersAndOverlongMetadataBeforeParsingAndStoring() {
        LogEventDto event = LogEventDto.builder()
                .id("nul-1")
                .source("ssh")
                .podName("p".repeat(300))
                .message("collected\u0000line")
                .rawLine("collected\u0000line")
                .labels(Map.of("sourceId", "123", "extra\u0000k", "extra\u0000v"))
                .build();

        LogParser mockParser = mock(LogParser.class);
        when(patternRegistry.selectParser(event)).thenReturn(mockParser);
        when(mockParser.parse(event)).thenAnswer(inv -> {
            LogEventDto seen = inv.getArgument(0);
            assertThat(seen.getMessage()).isEqualTo("collectedline");
            assertThat(seen.getRawLine()).isEqualTo("collectedline");
            assertThat(seen.getPodName()).hasSize(255);
            return new ParsedLog(seen.getMessage(), null, Severity.INFO, Map.of());
        });
        when(severityClassifier.classify(eq(event), any())).thenReturn(Severity.INFO);
        when(groupingService.fingerprint("collectedline", null, Severity.INFO)).thenReturn("fp-nul");
        when(groupingService.groupAll(anyCollection()))
                .thenReturn(new LogGroupingService.GroupingResult(Map.of("fp-nul", 10L), java.util.Set.of()));
        when(entryRepository.saveAll(anyList())).thenAnswer(inv -> inv.getArgument(0));

        TenantContext.runAs(1L, 1L, () -> service.processBatchAttempt(List.of(event)));

        @SuppressWarnings("unchecked")
        org.mockito.ArgumentCaptor<List<LogEntry>> saved = org.mockito.ArgumentCaptor.forClass(List.class);
        verify(entryRepository).saveAll(saved.capture());
        LogEntry stored = saved.getValue().getFirst();
        assertThat(stored.getMessage()).isEqualTo("collectedline");
        assertThat(stored.getRawLine()).isEqualTo("collectedline");
        assertThat(stored.getPodName()).hasSize(255);
        assertThat(event.getLabels()).containsEntry("extrak", "extrav");
    }

    @Test
    void normalizesOutOfRangeTimestampsAndKeepsBoundaryTimestamps() {
        Instant epoch = Instant.EPOCH;
        Instant soon = Instant.now().plus(Duration.ofHours(23));
        List<LogEventDto> events = List.of(
                LogEventDto.builder().id("t-null").message("m1").timestamp(null).build(),
                LogEventDto.builder().id("t-pre").message("m2")
                        .timestamp(Instant.parse("1969-12-31T23:59:59.999999999Z")).build(),
                LogEventDto.builder().id("t-post").message("m3")
                        .timestamp(Instant.parse("+10000-01-01T00:00:00Z")).build(),
                LogEventDto.builder().id("t-min").message("m4").timestamp(epoch).build(),
                LogEventDto.builder().id("t-max").message("m5").timestamp(soon).build());

        LogParser mockParser = mock(LogParser.class);
        when(patternRegistry.selectParser(any())).thenReturn(mockParser);
        when(mockParser.parse(any())).thenAnswer(inv -> {
            LogEventDto seen = inv.getArgument(0);
            return new ParsedLog(seen.getMessage(), null, Severity.INFO, Map.of());
        });
        when(severityClassifier.classify(any(), any())).thenReturn(Severity.INFO);
        when(groupingService.fingerprint(any(), any(), any())).thenReturn("fp-ts");
        when(groupingService.groupAll(anyCollection()))
                .thenReturn(new LogGroupingService.GroupingResult(Map.of("fp-ts", 20L), java.util.Set.of()));
        when(entryRepository.saveAll(anyList())).thenAnswer(inv -> inv.getArgument(0));

        Instant before = Instant.now();
        TenantContext.runAs(1L, 1L, () -> service.processBatchAttempt(events));
        Instant after = Instant.now();

        @SuppressWarnings("unchecked")
        org.mockito.ArgumentCaptor<List<LogEntry>> saved = org.mockito.ArgumentCaptor.forClass(List.class);
        verify(entryRepository).saveAll(saved.capture());
        List<LogEntry> entries = saved.getValue();
        assertThat(entries).hasSize(5);
        assertThat(entries.get(0).getTimestamp()).isBetween(before, after);
        assertThat(entries.get(1).getTimestamp()).isBetween(before, after);
        assertThat(entries.get(2).getTimestamp()).isBetween(before, after);
        assertThat(entries.get(3).getTimestamp()).isEqualTo(epoch);
        assertThat(entries.get(4).getTimestamp()).isEqualTo(soon);

        @SuppressWarnings("unchecked")
        org.mockito.ArgumentCaptor<java.util.Collection<LogGroupingService.GroupCandidate>> candidates =
                org.mockito.ArgumentCaptor.forClass(java.util.Collection.class);
        verify(groupingService).groupAll(candidates.capture());
        List<Instant> candidateTimestamps = candidates.getValue().stream()
                .map(LogGroupingService.GroupCandidate::timestamp)
                .toList();
        assertThat(candidateTimestamps).hasSize(5);
        assertThat(candidateTimestamps.get(0)).isBetween(before, after);
        assertThat(candidateTimestamps.get(1)).isBetween(before, after);
        assertThat(candidateTimestamps.get(2)).isBetween(before, after);
        assertThat(candidateTimestamps.get(3)).isEqualTo(epoch);
        assertThat(candidateTimestamps.get(4)).isEqualTo(soon);
    }

    private static LogEntryDto single(LogProcessorService.BatchResult result) {
        return result.entries().isEmpty() ? null : result.entries().getFirst();
    }
}
