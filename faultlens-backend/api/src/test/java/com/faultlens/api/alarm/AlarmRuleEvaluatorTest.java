package com.faultlens.api.alarm;

import static org.mockito.ArgumentMatchers.argThat;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.faultlens.common.text.LocalizedText;
import com.faultlens.api.model.AlarmChannel;
import com.faultlens.api.model.AlarmRule;
import com.faultlens.api.model.AlarmRuleType;
import com.faultlens.api.service.AlarmDispatcherService;
import com.faultlens.common.dto.LogEntryDto;
import com.faultlens.common.enums.Severity;
import com.faultlens.common.tenant.TenantContext;
import com.faultlens.processor.event.LogGroupCreatedEvent;
import com.faultlens.processor.event.LogGroupRegressedEvent;
import com.faultlens.processor.event.LogProcessedEvent;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.OptionalLong;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.slf4j.LoggerFactory;

class AlarmRuleEvaluatorTest {
    private AlarmRuleLoader loader;
    private AlarmRuleCache cache;
    private RuleWindowCounter counter;
    private AlarmDeduplicator dedup;
    private AlarmDispatcherService dispatcher;
    private AlarmRuleEvaluator evaluator;
    private final Set<String> dedupKeys = new HashSet<>();
    private final AtomicLong windowCount = new AtomicLong();

    @BeforeEach
    void setUp() {
        loader = mock(AlarmRuleLoader.class);
        cache = new AlarmRuleCache(loader);
        counter = mock(RuleWindowCounter.class);
        dedup = mock(AlarmDeduplicator.class);
        dispatcher = mock(AlarmDispatcherService.class);
        // Fake Redis semantics: counts accumulate, dedup keys are claimed once.
        when(counter.addAndCount(anyLong(), anyLong(), anyInt(), anyLong()))
                .thenAnswer(inv -> OptionalLong.of(windowCount.addAndGet(inv.getArgument(3))));
        when(dedup.tryAcquire(anyLong(), anyString(), any(Duration.class)))
                .thenAnswer(inv -> dedupKeys.add(inv.getArgument(1)));
        evaluator = new AlarmRuleEvaluator(cache, counter, dedup, dispatcher);
    }

    @Test
    void thresholdFiresOnceWhenReachedAndNotAgainDuringCooldown() {
        rules(threshold(1L, Severity.ERROR, 60, 5));

        process(batch(entries(4, Severity.ERROR, 1L)));
        verify(dispatcher, never()).raiseForRule(any(), any(), any(), any());

        process(batch(entries(1, Severity.ERROR, 1L))); // 5th → fires
        process(batch(entries(20, Severity.ERROR, 1L))); // still above, cooldown

        verify(dispatcher, times(1)).raiseForRule(any(AlarmRule.class), eq(Severity.ERROR), eq(1L),
                turkish("5 kayıt"));
    }

    @Test
    void thresholdCountsOnlyEntriesAtOrAboveTheSeverityAndOfTheRulesSources() {
        AlarmRule rule = threshold(1L, Severity.ERROR, 60, 3);
        rule.setSourceIds(List.of(7L));
        rules(rule);

        List<LogEntryDto> mixed = new ArrayList<>();
        mixed.addAll(entries(5, Severity.WARN, 7L));     // too low
        mixed.addAll(entries(5, Severity.ERROR, 8L));    // other source
        mixed.addAll(entries(2, Severity.CRITICAL, 7L)); // counts
        process(batch(mixed));

        verify(counter).addAndCount(1L, 1L, 60, 2L);
        verify(dispatcher, never()).raiseForRule(any(), any(), any(), any());
    }

    @Test
    void thresholdIsSkippedWhenTheCounterIsUnavailable() {
        rules(threshold(1L, Severity.ERROR, 60, 1));
        when(counter.addAndCount(anyLong(), anyLong(), anyInt(), anyLong())).thenReturn(OptionalLong.empty());

        process(batch(entries(10, Severity.ERROR, 1L)));

        verify(dispatcher, never()).raiseForRule(any(), any(), any(), any());
    }

    @Test
    void patternFiresOncePerGroupWithinTheCooldown() {
        rules(pattern(2L, Severity.INFO, "Connection (refused|reset)"));

        process(batch(List.of(
                entry(Severity.ERROR, 1L, 100L, "java.net.ConnectException: Connection refused"),
                entry(Severity.ERROR, 1L, 100L, "java.net.ConnectException: Connection refused"),
                entry(Severity.WARN, 1L, 200L, "upstream: Connection reset by peer"),
                entry(Severity.INFO, 1L, 300L, "connected fine"))));

        verify(dispatcher).raiseForRule(any(AlarmRule.class), eq(Severity.ERROR), eq(1L), turkish("Grup ID: 100"));
        verify(dispatcher).raiseForRule(any(AlarmRule.class), eq(Severity.WARN), eq(1L), turkish("Grup ID: 200"));
        verify(dispatcher, times(2)).raiseForRule(any(), any(), any(), any());
    }

    @Test
    void patternAlsoSearchesTheStackTrace() {
        rules(pattern(2L, Severity.ERROR, "OrderService\\.pay"));
        LogEntryDto e = entry(Severity.ERROR, 1L, 5L, "java.lang.IllegalStateException: boom");
        e.setStackTrace("\tat com.example.OrderService.pay(OrderService.java:42)");

        process(batch(List.of(e)));

        verify(dispatcher).raiseForRule(any(AlarmRule.class), eq(Severity.ERROR), eq(1L), any());
    }

    @Test
    void redosPatternFinishesQuicklyWithoutBlocking() {
        rules(pattern(2L, Severity.ERROR, ".*.*.*.*.*.*.*.*.*.*!"));
        LogEntryDto hostile = entry(Severity.ERROR, 1L, 5L, "a".repeat(200));

        assertTimeoutPreemptively(Duration.ofSeconds(5), () -> process(batch(List.of(hostile))));

        verify(dispatcher, never()).raiseForRule(any(), any(), any(), any());
    }

    @Test
    void storedUnsupportedPatternRuleIsSkippedWhileOtherRulesStillFire() {
        AlarmRule unsupported = pattern(1L, Severity.ERROR, "(?=boom)boom");
        AlarmRule valid = pattern(2L, Severity.ERROR, "boom");
        rules(unsupported, valid);

        process(batch(List.of(entry(Severity.ERROR, 1L, 9L, "boom"))));

        verify(dispatcher).raiseForRule(eq(valid), eq(Severity.ERROR), eq(1L), turkish("boom"));
        verify(dispatcher, never()).raiseForRule(eq(unsupported), any(), any(), any());
    }

    @Test
    void patternEvaluationIsBoundedToFirst65536Characters() {
        rules(pattern(2L, Severity.ERROR, "NEEDLE"));
        LogEntryDto beyondLimit = entry(Severity.ERROR, 1L, 10L,
                "a".repeat(AlarmPatterns.MAX_EVALUATED_CHARS) + "NEEDLE");
        LogEntryDto withinLimit = entry(Severity.ERROR, 1L, 11L,
                "a".repeat(AlarmPatterns.MAX_EVALUATED_CHARS - 6) + "NEEDLE");

        process(batch(List.of(beyondLimit, withinLimit)));

        verify(dispatcher, times(1)).raiseForRule(any(AlarmRule.class), eq(Severity.ERROR), eq(1L),
                turkish("Grup ID: 11"));
    }

    @Test
    void patternTimeBudgetSkipsRemainingPatternChecksWithOneWarnWhileThresholdStillFires() {
        AtomicLong nanoClock = new AtomicLong(0L);
        AlarmRuleEvaluator timedEvaluator = new AlarmRuleEvaluator(cache, counter, dedup, dispatcher, nanoClock::get);

        AlarmRule firstPattern = pattern(1L, Severity.ERROR, "boom");
        AlarmRule secondPattern = pattern(2L, Severity.ERROR, "boom");
        AlarmRule thresholdRule = threshold(3L, Severity.ERROR, 60, 2);
        rules(firstPattern, secondPattern, thresholdRule);

        when(dispatcher.raiseForRule(eq(firstPattern), any(), any(), any())).thenAnswer(inv -> {
            nanoClock.addAndGet(AlarmRuleEvaluator.PATTERN_BUDGET_NANOS);
            return null;
        });

        Logger logger = (Logger) LoggerFactory.getLogger(AlarmRuleEvaluator.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            TenantContext.runAs(1L, 1L, () -> timedEvaluator.onLogsProcessed(batch(List.of(
                    entry(Severity.ERROR, 1L, 10L, "SECRET_TOKEN boom one"),
                    entry(Severity.ERROR, 1L, 11L, "SECRET_TOKEN boom two")))));
        } finally {
            logger.detachAppender(appender);
            appender.stop();
        }

        verify(dispatcher, times(1)).raiseForRule(eq(firstPattern), eq(Severity.ERROR), eq(1L), turkish("Grup ID: 10"));
        verify(dispatcher, never()).raiseForRule(eq(secondPattern), any(), any(), any());
        verify(dispatcher, times(1)).raiseForRule(eq(thresholdRule), eq(Severity.ERROR), eq(1L), turkish("2 kayıt"));

        List<String> warns = appender.list.stream()
                .filter(e -> e.getLevel() == Level.WARN)
                .map(ILoggingEvent::getFormattedMessage)
                .toList();
        assertThat(warns).hasSize(1);
        assertThat(warns.getFirst()).contains("1").doesNotContain("SECRET_TOKEN");
    }

    @Test
    void stackOverflowErrorInOneRuleDoesNotStopTheNextRule() {
        AlarmRule overflowing = pattern(1L, Severity.ERROR, "boom");
        AlarmRule healthy = pattern(2L, Severity.ERROR, "boom");
        rules(overflowing, healthy);
        when(dispatcher.raiseForRule(eq(overflowing), any(), any(), any()))
                .thenThrow(new StackOverflowError("regex stack overflow"));

        process(batch(List.of(entry(Severity.ERROR, 1L, 9L, "boom"))));

        verify(dispatcher).raiseForRule(eq(healthy), eq(Severity.ERROR), eq(1L), turkish("boom"));
    }

    @Test
    void regressionRuleFiresOncePerRegression() {
        rules(rule(4L, AlarmRuleType.REGRESSION, Severity.ERROR));

        regressed(new LogGroupRegressedEvent(20L, Severity.ERROR, 1L, "boom", 1));
        regressed(new LogGroupRegressedEvent(20L, Severity.ERROR, 1L, "boom", 1)); // same regression
        regressed(new LogGroupRegressedEvent(20L, Severity.ERROR, 1L, "boom", 2)); // regressed again
        regressed(new LogGroupRegressedEvent(21L, Severity.WARN, 1L, "minor", 1)); // too low

        verify(dispatcher).raiseForRule(any(AlarmRule.class), eq(Severity.ERROR), eq(1L), turkish("1. regresyon"));
        verify(dispatcher).raiseForRule(any(AlarmRule.class), eq(Severity.ERROR), eq(1L), turkish("2. regresyon"));
        verify(dispatcher, times(2)).raiseForRule(any(), any(), any(), any());
    }

    @Test
    void newGroupRulesIgnoreRegressionsAndViceVersa() {
        rules(rule(3L, AlarmRuleType.NEW_GROUP, Severity.ERROR));
        regressed(new LogGroupRegressedEvent(20L, Severity.ERROR, 1L, "boom", 1));

        rules(rule(4L, AlarmRuleType.REGRESSION, Severity.ERROR));
        created(new LogGroupCreatedEvent(11L, Severity.ERROR, 1L, "boom"));

        verify(dispatcher, never()).raiseForRule(any(), any(), any(), any());
    }

    @Test
    void entriesOfIgnoredGroupsRaiseNoAlarms() {
        rules(pattern(2L, Severity.ERROR, "boom"), threshold(1L, Severity.ERROR, 60, 2));

        process(new LogProcessedEvent(List.of(), List.of(
                entry(Severity.ERROR, 1L, 100L, "boom"),
                entry(Severity.ERROR, 1L, 100L, "boom"),
                entry(Severity.ERROR, 1L, 200L, "boom")), Set.of(100L)));

        // Only the entry of group 200 counts: the pattern fires for it, the threshold (2) is not reached.
        verify(counter).addAndCount(1L, 1L, 60, 1L);
        verify(dispatcher).raiseForRule(any(AlarmRule.class), eq(Severity.ERROR), eq(1L), turkish("Grup ID: 200"));
        verify(dispatcher, times(1)).raiseForRule(any(), any(), any(), any());
    }

    @Test
    void newGroupRuleFiresForNewGroupsOfEnoughSeverity() {
        rules(rule(3L, AlarmRuleType.NEW_GROUP, Severity.ERROR));

        created(new LogGroupCreatedEvent(10L, Severity.WARN, 1L, "a warning"));
        created(new LogGroupCreatedEvent(11L, Severity.ERROR, 1L, "java.lang.NullPointerException"));
        created(new LogGroupCreatedEvent(12L, Severity.CRITICAL, null, "OutOfMemoryError"));

        verify(dispatcher).raiseForRule(any(AlarmRule.class), eq(Severity.ERROR), eq(1L), turkish("Grup ID: 11"));
        verify(dispatcher).raiseForRule(any(AlarmRule.class), eq(Severity.CRITICAL), isNull(), turkish("Grup ID: 12"));
        verify(dispatcher, times(2)).raiseForRule(any(), any(), any(), any());
    }

    @Test
    void everyRuleTypeWritesItsMessageInBothLanguages() {
        AlarmRule threshold = threshold(1L, Severity.ERROR, 60, 1);
        AlarmRule pattern = pattern(2L, Severity.ERROR, "boom");
        rules(threshold, pattern, rule(3L, AlarmRuleType.NEW_GROUP, Severity.ERROR),
                rule(4L, AlarmRuleType.REGRESSION, Severity.ERROR));

        process(batch(List.of(entry(Severity.ERROR, 1L, 9L, "boom"))));
        created(new LogGroupCreatedEvent(11L, Severity.ERROR, 1L, "boom"));
        regressed(new LogGroupRegressedEvent(20L, Severity.ERROR, 1L, "boom", 2));

        ArgumentCaptor<LocalizedText> messages = ArgumentCaptor.forClass(LocalizedText.class);
        verify(dispatcher, times(4)).raiseForRule(any(), any(), any(), messages.capture());
        assertThat(messages.getAllValues()).containsExactlyInAnyOrder(
                new LocalizedText("Eşik aşıldı: son 60 sn içinde 1 kayıt (eşik 1, seviye ≥ ERROR)",
                        "Threshold exceeded: 1 records in the last 60 s (threshold 1, severity ≥ ERROR)"),
                new LocalizedText("Desen eşleşti: /boom/ (Grup ID: 9)\nboom",
                        "Pattern matched: /boom/ (Group ID: 9)\nboom"),
                new LocalizedText("Yeni hata grubu (Grup ID: 11)\nboom", "New error group (Group ID: 11)\nboom"),
                new LocalizedText("Çözülmüş hata grubu tekrar görüldü (Grup ID: 20, 2. regresyon)\nboom",
                        "Resolved error group seen again (Group ID: 20, regression 2)\nboom"));
    }

    @Test
    void disabledRulesAreNotLoaded() {
        when(loader.loadForProject(1L)).thenReturn(List.of());

        process(batch(entries(100, Severity.CRITICAL, 1L)));

        verify(dispatcher, never()).raiseForRule(any(), any(), any(), any());
    }

    @Test
    void oneFailingRuleDoesNotStopTheOthers() {
        AlarmRule broken = threshold(1L, Severity.ERROR, 60, 1);
        rules(broken, pattern(2L, Severity.ERROR, "boom"));
        when(counter.addAndCount(eq(1L), eq(1L), anyInt(), anyLong())).thenThrow(new IllegalStateException("bug"));

        process(batch(List.of(entry(Severity.ERROR, 1L, 9L, "boom"))));

        verify(dispatcher).raiseForRule(any(AlarmRule.class), eq(Severity.ERROR), eq(1L), turkish("boom"));
    }

    @Test
    void failingGroupLifecycleRuleDoesNotStopOtherRules() {
        AlarmRule brokenCreate = rule(11L, AlarmRuleType.NEW_GROUP, Severity.ERROR);
        AlarmRule workingCreate = rule(12L, AlarmRuleType.NEW_GROUP, Severity.ERROR);
        AlarmRule brokenRegress = rule(13L, AlarmRuleType.REGRESSION, Severity.ERROR);
        AlarmRule workingRegress = rule(14L, AlarmRuleType.REGRESSION, Severity.ERROR);
        rules(brokenCreate, workingCreate, brokenRegress, workingRegress);
        when(dispatcher.raiseForRule(eq(brokenCreate), any(), any(), any()))
                .thenThrow(new IllegalStateException("broken new group"));
        when(dispatcher.raiseForRule(eq(brokenRegress), any(), any(), any()))
                .thenThrow(new IllegalStateException("broken regression"));

        created(new LogGroupCreatedEvent(50L, Severity.ERROR, 1L, "boom"));
        regressed(new LogGroupRegressedEvent(50L, Severity.ERROR, 1L, "boom", 1));

        verify(dispatcher).raiseForRule(eq(workingCreate), eq(Severity.ERROR), eq(1L), turkish("Grup ID: 50"));
        verify(dispatcher).raiseForRule(eq(workingRegress), eq(Severity.ERROR), eq(1L), turkish("1. regresyon"));
    }

    @Test
    void evaluatesOnlyTheCurrentProjectsRules() {
        AlarmRule projectOneRule = rule(21L, AlarmRuleType.PATTERN, Severity.ERROR);
        projectOneRule.setPattern("same-error");
        projectOneRule.setProjectId(1L);
        AlarmRule projectTwoRule = rule(22L, AlarmRuleType.PATTERN, Severity.ERROR);
        projectTwoRule.setPattern("same-error");
        projectTwoRule.setProjectId(2L);
        when(loader.loadForProject(1L)).thenReturn(List.of(projectOneRule));
        when(loader.loadForProject(2L)).thenReturn(List.of(projectTwoRule));
        LogProcessedEvent sameError = batch(List.of(entry(Severity.ERROR, 8L, 90L, "same-error")));

        process(sameError);
        TenantContext.runAs(1L, 2L, () -> evaluator.onLogsProcessed(sameError));

        ArgumentCaptor<AlarmRule> raised = ArgumentCaptor.forClass(AlarmRule.class);
        verify(dispatcher, times(2)).raiseForRule(raised.capture(), eq(Severity.ERROR), eq(8L), any());
        assertThat(raised.getAllValues()).extracting(AlarmRule::getId).containsExactly(21L, 22L);
        verify(loader).loadForProject(1L);
        verify(loader).loadForProject(2L);
    }

    private static LocalizedText turkish(String part) {
        return argThat(message -> message != null && message.tr().contains(part));
    }

    private void rules(AlarmRule... rules) {
        when(loader.loadForProject(1L)).thenReturn(List.of(rules));
        cache.markStale(1L);
    }

    private void process(LogProcessedEvent event) {
        TenantContext.runAs(1L, 1L, () -> evaluator.onLogsProcessed(event));
    }

    private void created(LogGroupCreatedEvent event) {
        TenantContext.runAs(1L, 1L, () -> evaluator.onGroupCreated(event));
    }

    private void regressed(LogGroupRegressedEvent event) {
        TenantContext.runAs(1L, 1L, () -> evaluator.onGroupRegressed(event));
    }

    private static AlarmRule rule(Long id, AlarmRuleType type, Severity severity) {
        return AlarmRule.builder().id(id).name("rule " + id).type(type).severity(severity)
                .channels(new ArrayList<>(List.of(AlarmChannel.IN_APP))).cooldownSec(900).enabled(true).build();
    }

    private static AlarmRule threshold(Long id, Severity severity, int windowSec, int threshold) {
        AlarmRule rule = rule(id, AlarmRuleType.THRESHOLD, severity);
        rule.setWindowSec(windowSec);
        rule.setThreshold(threshold);
        return rule;
    }

    private static AlarmRule pattern(Long id, Severity severity, String regex) {
        AlarmRule rule = rule(id, AlarmRuleType.PATTERN, severity);
        rule.setPattern(regex);
        return rule;
    }

    private static List<LogEntryDto> entries(int n, Severity severity, Long sourceId) {
        List<LogEntryDto> list = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            list.add(entry(severity, sourceId, 1L, "line " + i));
        }
        return list;
    }

    private static LogEntryDto entry(Severity severity, Long sourceId, Long groupId, String message) {
        return LogEntryDto.builder().id((long) message.hashCode()).severity(severity).sourceId(sourceId)
                .groupId(groupId).message(message).build();
    }

    private static LogProcessedEvent batch(List<LogEntryDto> entries) {
        return new LogProcessedEvent(List.of(), entries);
    }
}
