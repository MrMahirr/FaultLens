package com.faultlens.processor.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.faultlens.common.dto.LogEventDto;
import com.faultlens.common.enums.Severity;
import com.faultlens.common.tenant.TenantContext;
import com.faultlens.processor.classifier.SeverityClassifier;
import com.faultlens.processor.model.LogEntry;
import com.faultlens.processor.parser.GenericLogParser;
import com.faultlens.processor.parser.JavaStackTraceParser;
import com.faultlens.processor.parser.LogParser;
import com.faultlens.processor.parser.LogTextLimit;
import com.faultlens.processor.parser.NginxLogParser;
import com.faultlens.processor.parser.ParsedLog;
import com.faultlens.processor.parser.PatternRegistry;
import com.faultlens.processor.parser.SpringBootLogParser;
import com.faultlens.processor.repository.LogEntryRepository;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.ArgumentCaptor;
import org.springframework.context.ApplicationEventPublisher;

/**
 * Verifies built-in processor regexes stay linear and non-recursive on hostile inputs while
 * keeping ordinary parsing, normalization and group fingerprints unchanged (P11 / 23).
 */
class ProcessorRegexSafetyTest {
    private static final Duration TIMEOUT = Duration.ofSeconds(5);

    private PatternRegistry registry;
    private SeverityClassifier classifier;
    private LogGroupingService groupingService;

    @BeforeEach
    void setUp() {
        registry = new PatternRegistry(List.of(
                new SpringBootLogParser(),
                new JavaStackTraceParser(),
                new NginxLogParser(),
                new GenericLogParser()));
        registry.afterPropertiesSet();
        classifier = new SeverityClassifier();
        groupingService = new LogGroupingService(null, null);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("hostileInputs")
    void hostileInputsParseAndNormalizeQuicklyWithoutError(String label, String text) {
        LogEventDto event = event(text);
        assertTimeoutPreemptively(TIMEOUT, () -> {
            LogParser parser = registry.selectParser(event);
            ParsedLog parsed = parser.parse(event);
            Severity severity = classifier.classify(event, parsed);
            String normalized = MessageNormalizer.normalize(
                    parsed.stackTrace() != null ? parsed.stackTrace() : parsed.parsedMessage());
            String fp = groupingService.fingerprint(parsed.parsedMessage(), parsed.stackTrace(), severity);
            assertThat(normalized).isNotNull();
            assertThat(fp).hasSize(64);
        }, label);
    }

    static Stream<Arguments> hostileInputs() {
        return Stream.of(
                Arguments.of("repeated-number-dots", "1.".repeat(30_000)),
                Arguments.of("repeated-package-dots", "a.".repeat(30_000)),
                Arguments.of("repeated-email-domain", "a@" + "a.".repeat(30_000)),
                Arguments.of("newlines-between-letters", "a\n" + "\n".repeat(65_000) + "b"),
                Arguments.of("plain-spaces", " ".repeat(64_000)),
                Arguments.of("spring-boot-spaces", "2024-01-15 14:23:01.123 ERROR " + " ".repeat(64_000)),
                Arguments.of("131k-repeated-number-dots", "1.".repeat(65_536)),
                Arguments.of("131k-repeated-package-dots", "a.".repeat(65_536)),
                Arguments.of("131k-repeated-email-domain", "a@" + "a.".repeat(65_536)),
                Arguments.of("131k-repeated-email-hyphens", "a@" + "-".repeat(131_072)),
                Arguments.of("131k-repeated-hex-letters", "a".repeat(131_072)),
                Arguments.of("131k-newlines-between-letters", "a\n" + "\n".repeat(131_072) + "b"),
                Arguments.of("131k-spaces-and-tabs", " \t".repeat(65_536)),
                Arguments.of("131k-nginx-spaces-in-url",
                        "10.0.0.5 - - [15/Jan/2026:14:23:01 +0000] \"GET /" + " HTTP/1.1 ".repeat(13_107)));
    }

    @Test
    void hostileBatchEventsDoNotBlockAValidEventInTheSameBatch() {
        LogGroupingService mockGrouping = mock(LogGroupingService.class);
        when(mockGrouping.fingerprint(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any()))
                .thenAnswer(inv -> groupingService.fingerprint(inv.getArgument(0), inv.getArgument(1), inv.getArgument(2)));
        when(mockGrouping.groupAll(anyCollection())).thenAnswer(inv -> {
            Collection<LogGroupingService.GroupCandidate> candidates = inv.getArgument(0);
            Map<String, Long> ids = new HashMap<>();
            long nextId = 100L;
            for (LogGroupingService.GroupCandidate c : candidates) {
                assertThat(c.fingerprint()).as("groupAll receives precomputed fingerprint").isNotNull();
                ids.putIfAbsent(c.fingerprint(), nextId++);
            }
            return new LogGroupingService.GroupingResult(ids, Set.of());
        });
        LogEntryRepository repository = mock(LogEntryRepository.class);
        when(repository.saveAll(anyList())).thenAnswer(inv -> {
            List<LogEntry> entries = inv.getArgument(0);
            long id = 1L;
            for (LogEntry entry : entries) {
                entry.setId(id++);
            }
            return entries;
        });
        ApplicationEventPublisher publisher = mock(ApplicationEventPublisher.class);
        LogProcessorService processor = new LogProcessorService(
                registry, classifier, mockGrouping, repository, publisher);

        List<LogEventDto> batch = new ArrayList<>();
        hostileInputs().map(args -> event((String) args.get()[1])).forEach(batch::add);
        LogEventDto valid = event("2024-01-15 14:23:01.123 ERROR 123 --- [main] c.e.Orders : Order 42 failed");
        batch.add(valid);

        LogProcessorService.BatchResult result = assertTimeoutPreemptively(TIMEOUT, () ->
                TenantContext.runAs(1L, 1L, () -> processor.processBatchAttempt(batch)));

        assertThat(result.invalidEvents()).isEmpty();
        assertThat(result.entries()).hasSize(batch.size());

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<LogEntry>> saved = ArgumentCaptor.forClass(List.class);
        verify(repository).saveAll(saved.capture());
        assertThat(saved.getValue())
                .anySatisfy(entry -> {
                    assertThat(entry.getMessage()).isEqualTo("Order 42 failed");
                    assertThat(entry.getSeverity()).isEqualTo(Severity.ERROR);
                    assertThat(entry.getGroupId()).isNotNull();
                });
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("ordinaryLines")
    void ordinaryLinesKeepExistingParserNormalizationStackTraceAndFingerprint(
            String name,
            String input,
            Class<? extends LogParser> expectedParser,
            Severity expectedSeverity,
            String expectedParsedMessage,
            String expectedStackTrace,
            String expectedNormalized,
            String expectedFingerprintBasis) {
        LogEventDto event = event(input);

        LogParser parser = registry.selectParser(event);
        ParsedLog parsed = parser.parse(event);
        Severity severity = classifier.classify(event, parsed);
        String basisSource = parsed.stackTrace() != null && !parsed.stackTrace().isBlank()
                ? parsed.stackTrace() : parsed.parsedMessage();
        String normalized = MessageNormalizer.normalize(basisSource);
        String fingerprint = groupingService.fingerprint(parsed.parsedMessage(), parsed.stackTrace(), severity);

        assertThat(parser).as(name + " parser").isInstanceOf(expectedParser);
        assertThat(severity).as(name + " severity").isEqualTo(expectedSeverity);
        assertThat(parsed.parsedMessage()).as(name + " parsedMessage").isEqualTo(expectedParsedMessage);
        assertThat(parsed.stackTrace()).as(name + " stackTrace").isEqualTo(expectedStackTrace);
        assertThat(normalized).as(name + " normalized").isEqualTo(expectedNormalized);
        assertThat(fingerprint).as(name + " fingerprint").isEqualTo(sha256Hex(expectedFingerprintBasis));
    }

    static Stream<Arguments> ordinaryLines() {
        String bootTrace = "java.lang.IllegalStateException: order 17 already shipped\n"
                + "\tat com.example.BillingService.charge(BillingService.java:42)";
        String fullTrace = "Exception in thread \"main\" com.example.Orders$InvalidStateException: order 9001 failed\n"
                + "\tat com.example.Orders.ship(Orders.java:42)\n"
                + "Caused by: java.io.IOException: timeout after 3000ms";
        String plainHeader = "java.lang.IllegalStateException: request 3f2b8c1e-9a7d-4e21-b6aa-0c5d2e1f9b77 rejected";
        String causedBy = "Caused by: java.net.ConnectException: Connection refused 172.18.0.4:8080";
        String genericLine = "2026-11-05T10:00:00.123Z worker-3 ERROR object 0x7ffe2a3c sha 9031263abcdef0 v1.2.3";
        String wholeWordLine = "Health check finished: errorCount=0 warnings=0 in 45ms";

        return Stream.of(
                Arguments.of(
                        "spring-boot-plain",
                        "2024-01-15 14:23:01.123 ERROR 123 --- [main] c.e.OrderService : Order 42 failed for ops@example.com from 10.0.3.17",
                        SpringBootLogParser.class,
                        Severity.ERROR,
                        "Order 42 failed for ops@example.com from 10.0.3.17",
                        null,
                        "Order <n> failed for <email> from <ip>",
                        "ERROR:Order <n> failed for <email> from <ip>"),
                Arguments.of(
                        "spring-boot-3.2-warn-with-stacktrace",
                        "2026-06-05T19:02:36.647Z  WARN 1 --- [billing] [nio-exec-7] c.e.BillingService : Retry 3 after error\n"
                                + bootTrace,
                        SpringBootLogParser.class,
                        Severity.WARN,
                        "Retry 3 after error",
                        bootTrace,
                        "java.lang.IllegalStateException: order <n> already shipped at com.example.BillingService.charge(BillingService.java:<n>)",
                        "java.lang.IllegalStateException: order <n> already shipped at com.example.BillingService.charge(BillingService.java:<n>)"),
                Arguments.of(
                        "java-stacktrace-inner-class-and-caused-by",
                        fullTrace,
                        JavaStackTraceParser.class,
                        Severity.ERROR,
                        "Exception in thread \"main\" com.example.Orders$InvalidStateException: order 9001 failed",
                        fullTrace,
                        "Exception in thread \"main\" com.example.Orders$InvalidStateException: order <n> failed at com.example.Orders.ship(Orders.java:<n>) Caused by: java.io.IOException: timeout after <n>ms",
                        "Exception in thread \"main\" com.example.Orders$InvalidStateException: order <n> failed at com.example.Orders.ship(Orders.java:<n>) Caused by: java.io.IOException: timeout after <n>ms"),
                Arguments.of(
                        "java-exception-header-only",
                        plainHeader,
                        JavaStackTraceParser.class,
                        Severity.ERROR,
                        plainHeader,
                        plainHeader,
                        "java.lang.IllegalStateException: request <uuid> rejected",
                        "java.lang.IllegalStateException: request <uuid> rejected"),
                Arguments.of(
                        "java-caused-by-line",
                        causedBy,
                        JavaStackTraceParser.class,
                        Severity.ERROR,
                        causedBy,
                        causedBy,
                        "Caused by: java.net.ConnectException: Connection refused <ip>",
                        "Caused by: java.net.ConnectException: Connection refused <ip>"),
                Arguments.of(
                        "nginx-5xx",
                        "10.0.0.5 - - [15/Jan/2026:14:23:01 +0000] \"GET /api/v1/orders/123 HTTP/1.1\" 502 552 \"-\" \"curl/8.5.0\"",
                        NginxLogParser.class,
                        Severity.ERROR,
                        "GET /api/v1/orders/123 -> 502",
                        null,
                        "GET /api/v<n>/orders/<n> -> <n>",
                        "ERROR:GET /api/v<n>/orders/<n> -> <n>"),
                Arguments.of(
                        "nginx-5xx-url-with-space",
                        "10.0.0.5 - - [15/Jan/2026:14:23:01 +0000] \"GET /files/my report 2.pdf HTTP/1.1\" 500 552 \"-\" \"curl/8.5.0\"",
                        NginxLogParser.class,
                        Severity.ERROR,
                        "GET /files/my report 2.pdf -> 500",
                        null,
                        "GET /files/my report <n>.pdf -> <n>",
                        "ERROR:GET /files/my report <n>.pdf -> <n>"),
                Arguments.of(
                        "nginx-4xx",
                        "10.0.0.5 - - [15/Jan/2026:14:23:01 +0000] \"POST /api/v2/items/99 HTTP/1.1\" 404 120 \"-\" \"Mozilla/5.0\"",
                        NginxLogParser.class,
                        Severity.WARN,
                        "POST /api/v2/items/99 -> 404",
                        null,
                        "POST /api/v<n>/items/<n> -> <n>",
                        "WARN:POST /api/v<n>/items/<n> -> <n>"),
                Arguments.of(
                        "generic-error-with-variables",
                        genericLine,
                        GenericLogParser.class,
                        Severity.ERROR,
                        genericLine,
                        null,
                        "<ts> worker-<n> ERROR object <hex> sha <hex> v<n>",
                        "ERROR:<ts> worker-<n> ERROR object <hex> sha <hex> v<n>"),
                Arguments.of(
                        "generic-whole-word-guard",
                        wholeWordLine,
                        GenericLogParser.class,
                        Severity.INFO,
                        wholeWordLine,
                        null,
                        "Health check finished: errorCount=<n> warnings=<n> in <n>ms",
                        "INFO:Health check finished: errorCount=<n> warnings=<n> in <n>ms"));
    }

    @Test
    void longMessageStillKeepsItsFullMessageAndFullStackTrace() {
        String longPayload = "p".repeat(LogTextLimit.MAX_PARSE_CHARS + 4_000);
        String stackTrace = "java.lang.IllegalStateException: tail\n\tat com.example.App.run(App.java:99)";
        String raw = "2024-01-15 14:23:01.123 ERROR 123 --- [main] c.e.App : " + longPayload + "\n" + stackTrace;

        LogEventDto event = event(raw);
        LogParser parser = registry.selectParser(event);
        ParsedLog parsed = parser.parse(event);

        assertThat(parser).isInstanceOf(SpringBootLogParser.class);
        assertThat(parsed.parsedMessage()).isEqualTo(longPayload);
        assertThat(parsed.stackTrace()).isEqualTo(stackTrace);
        assertThat(parsed.severity()).isEqualTo(Severity.ERROR);
    }

    @Test
    void ingestLayoutWith9000CharMessageAndStackTraceIsDetectedAndKept() {
        String longMessage = "m".repeat(9_000);
        String stackTrace = "java.lang.IllegalStateException: order failed\n"
                + "\tat com.example.OrderService.place(OrderService.java:42)";
        String combined = longMessage + "\n" + stackTrace;

        LogEventDto event = event(combined);
        LogParser parser = registry.selectParser(event);
        ParsedLog parsed = parser.parse(event);
        Severity severity = classifier.classify(event, parsed);

        assertThat(parser).isInstanceOf(JavaStackTraceParser.class);
        assertThat(severity).isEqualTo(Severity.ERROR);
        assertThat(parsed.parsedMessage()).isEqualTo(longMessage);
        assertThat(parsed.stackTrace()).isEqualTo(combined);
    }

    @Test
    void longTracesDifferingOnlyInLastCausedByHaveDifferentFingerprints() {
        String frame = "\tat com.example.service.DeepCallChainService.processStep(DeepCallChainService.java:123)\n";
        String prefix = "java.lang.RuntimeException: outer failure\n" + frame.repeat(150);
        assertThat(prefix.length()).isGreaterThan(12_000);

        String traceA = prefix + "Caused by: java.io.IOException: disk full";
        String traceB = prefix + "Caused by: java.sql.SQLException: deadlock detected";

        String fpA = groupingService.fingerprint("outer failure", traceA, Severity.ERROR);
        String fpB = groupingService.fingerprint("outer failure", traceB, Severity.ERROR);

        assertThat(fpA).isNotEqualTo(fpB);
    }

    private static LogEventDto event(String text) {
        return LogEventDto.builder()
                .id("evt-1")
                .source("test")
                .message(text)
                .rawLine(text)
                .timestamp(Instant.parse("2026-11-05T10:00:00Z"))
                .build();
    }

    private static String sha256Hex(String basis) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(basis.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }
}
