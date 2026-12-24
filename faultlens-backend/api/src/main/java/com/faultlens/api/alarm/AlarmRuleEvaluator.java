package com.faultlens.api.alarm;

import com.faultlens.api.alarm.AlarmRuleCache.CompiledRule;
import com.faultlens.api.model.AlarmRule;
import com.faultlens.api.model.AlarmRuleType;
import com.faultlens.api.service.AlarmDispatcherService;
import com.faultlens.common.dto.LogEntryDto;
import com.faultlens.common.tenant.TenantContext;
import com.faultlens.common.text.LocalizedText;
import com.faultlens.processor.event.LogGroupCreatedEvent;
import com.faultlens.processor.event.LogGroupRegressedEvent;
import com.faultlens.processor.event.LogProcessedEvent;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.OptionalLong;
import java.util.function.LongSupplier;
import com.google.re2j.Pattern;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

/** Evaluates compiled rules for the project whose processor transaction emitted each event. */
@Slf4j
@Component
public class AlarmRuleEvaluator {
    static final long PATTERN_BUDGET_NANOS = Duration.ofSeconds(2).toNanos();

    private final AlarmRuleCache ruleCache;
    private final RuleWindowCounter windowCounter;
    private final AlarmDeduplicator deduplicator;
    private final AlarmDispatcherService dispatcher;
    private final LongSupplier nanoClock;

    @Autowired
    public AlarmRuleEvaluator(AlarmRuleCache ruleCache, RuleWindowCounter windowCounter,
                              AlarmDeduplicator deduplicator, AlarmDispatcherService dispatcher) {
        this(ruleCache, windowCounter, deduplicator, dispatcher, System::nanoTime);
    }

    AlarmRuleEvaluator(AlarmRuleCache ruleCache, RuleWindowCounter windowCounter,
                       AlarmDeduplicator deduplicator, AlarmDispatcherService dispatcher,
                       LongSupplier nanoClock) {
        this.ruleCache = ruleCache;
        this.windowCounter = windowCounter;
        this.deduplicator = deduplicator;
        this.dispatcher = dispatcher;
        this.nanoClock = nanoClock;
    }

    /** Invalidates only the changed project after its write has committed. */
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onRulesChanged(AlarmRulesChangedEvent event) {
        ruleCache.markStale(event.projectId());
    }

    /** THRESHOLD and PATTERN rules over the processed entries of one project batch. */
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onLogsProcessed(LogProcessedEvent event) {
        long projectId = TenantContext.requireProjectId();
        List<CompiledRule> current = ruleCache.rulesFor(projectId);
        if (current.isEmpty() || event.toPublish() == null || event.toPublish().isEmpty()) {
            return;
        }
        List<LogEntryDto> entries = event.mutedGroupIds().isEmpty() ? event.toPublish()
                : event.toPublish().stream().filter(entry -> !event.isMuted(entry)).toList();
        if (entries.isEmpty()) {
            return;
        }
        boolean patternTimerStarted = false;
        long patternStartNanos = 0L;
        boolean patternBudgetExhausted = false;
        for (CompiledRule compiled : current) {
            try {
                switch (compiled.rule().getType()) {
                    case THRESHOLD -> evaluateThreshold(projectId, compiled.rule(), entries);
                    case PATTERN -> {
                        if (compiled.pattern() != null && !patternBudgetExhausted) {
                            if (!patternTimerStarted) {
                                patternStartNanos = nanoClock.getAsLong();
                                patternTimerStarted = true;
                            } else if (isPatternBudgetExhausted(patternStartNanos)) {
                                patternBudgetExhausted = true;
                                warnPatternBudgetExhausted(projectId);
                            }
                            if (!patternBudgetExhausted
                                    && !evaluatePattern(projectId, compiled, entries, patternStartNanos)) {
                                patternBudgetExhausted = true;
                                warnPatternBudgetExhausted(projectId);
                            }
                        }
                    }
                    case NEW_GROUP, REGRESSION -> {
                        // Those rule types are evaluated by their group lifecycle callbacks.
                    }
                }
            } catch (RuntimeException | StackOverflowError ex) {
                log.error("Alarm rule {} failed", compiled.rule().getId(), ex);
            }
        }
    }

    /** NEW_GROUP rules: a log group was created. */
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onGroupCreated(LogGroupCreatedEvent event) {
        long projectId = TenantContext.requireProjectId();
        for (CompiledRule compiled : ruleCache.rulesFor(projectId)) {
            try {
                AlarmRule rule = compiled.rule();
                if (rule.getType() != AlarmRuleType.NEW_GROUP || !rule.appliesTo(event.sourceId())
                        || !rule.accepts(event.severity())) {
                    continue;
                }
                if (deduplicator.tryAcquire(projectId, "rule:" + rule.getId() + ":group:" + event.groupId(), cooldown(rule))) {
                    dispatcher.raiseForRule(rule, event.severity(), event.sourceId(),
                            LocalizedText.format("Yeni hata grubu (Grup ID: %d)\n%s", "New error group (Group ID: %d)\n%s",
                                    event.groupId(), abbreviate(event.firstMessage())));
                }
            } catch (RuntimeException | StackOverflowError ex) {
                log.error("Alarm rule {} failed", compiled.rule().getId(), ex);
            }
        }
    }

    /** REGRESSION rules: a resolved group was seen again, deduplicated per reopening. */
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onGroupRegressed(LogGroupRegressedEvent event) {
        long projectId = TenantContext.requireProjectId();
        for (CompiledRule compiled : ruleCache.rulesFor(projectId)) {
            try {
                AlarmRule rule = compiled.rule();
                if (rule.getType() != AlarmRuleType.REGRESSION || !rule.appliesTo(event.sourceId())
                        || !rule.accepts(event.severity())) {
                    continue;
                }
                String key = "rule:" + rule.getId() + ":group:" + event.groupId()
                        + ":regression:" + event.regressionCount();
                if (deduplicator.tryAcquire(projectId, key, cooldown(rule))) {
                    dispatcher.raiseForRule(rule, event.severity(), event.sourceId(),
                            LocalizedText.format("Çözülmüş hata grubu tekrar görüldü (Grup ID: %d, %d. regresyon)\n%s",
                                    "Resolved error group seen again (Group ID: %d, regression %d)\n%s",
                                    event.groupId(), event.regressionCount(), abbreviate(event.firstMessage())));
                }
            } catch (RuntimeException | StackOverflowError ex) {
                log.error("Alarm rule {} failed", compiled.rule().getId(), ex);
            }
        }
    }

    private void evaluateThreshold(long projectId, AlarmRule rule, List<LogEntryDto> entries) {
        Map<Long, Long> matchesPerSource = new HashMap<>();
        long matches = 0;
        for (LogEntryDto entry : entries) {
            if (rule.appliesTo(entry.getSourceId()) && rule.accepts(entry.getSeverity())) {
                matches++;
                matchesPerSource.merge(entry.getSourceId() == null ? -1L : entry.getSourceId(), 1L, Long::sum);
            }
        }
        if (matches == 0) {
            return;
        }
        OptionalLong count = windowCounter.addAndCount(projectId, rule.getId(), rule.getWindowSec(), matches);
        if (count.isEmpty() || count.getAsLong() < rule.getThreshold()) {
            return;
        }
        if (deduplicator.tryAcquire(projectId, "rule:" + rule.getId(), cooldown(rule))) {
            Long sourceId = matchesPerSource.size() == 1 ? matchesPerSource.keySet().iterator().next() : null;
            dispatcher.raiseForRule(rule, rule.getSeverity(), sourceId != null && sourceId < 0 ? null : sourceId,
                    LocalizedText.format("Eşik aşıldı: son %d sn içinde %d kayıt (eşik %d, seviye ≥ %s)",
                            "Threshold exceeded: %2$d records in the last %1$d s (threshold %3$d, severity ≥ %4$s)",
                            rule.getWindowSec(), count.getAsLong(), rule.getThreshold(), rule.getSeverity()));
        }
    }

    /** Returns {@code false} when the batch pattern time budget is exhausted before finishing. */
    private boolean evaluatePattern(long projectId, CompiledRule compiled, List<LogEntryDto> entries,
                                    long patternStartNanos) {
        AlarmRule rule = compiled.rule();
        Pattern pattern = compiled.pattern();
        if (pattern == null) {
            return true;
        }
        for (int i = 0; i < entries.size(); i++) {
            if (i > 0 && isPatternBudgetExhausted(patternStartNanos)) {
                return false;
            }
            LogEntryDto entry = entries.get(i);
            if (!rule.appliesTo(entry.getSourceId()) || !rule.accepts(entry.getSeverity())) {
                continue;
            }
            String text = boundedText(entry);
            if (!pattern.matcher(text).find()) {
                continue;
            }
            String matchScope = entry.getGroupId() == null ? "entry:" + entry.getId() : "group:" + entry.getGroupId();
            if (deduplicator.tryAcquire(projectId, "rule:" + rule.getId() + ":" + matchScope, cooldown(rule))) {
                dispatcher.raiseForRule(rule, entry.getSeverity(), entry.getSourceId(),
                        LocalizedText.format("Desen eşleşti: /%s/ (Grup ID: %s)\n%s", "Pattern matched: /%s/ (Group ID: %s)\n%s",
                                rule.getPattern(), entry.getGroupId(), abbreviate(entry.getMessage())));
            }
        }
        return true;
    }

    private boolean isPatternBudgetExhausted(long startNanos) {
        return nanoClock.getAsLong() - startNanos >= PATTERN_BUDGET_NANOS;
    }

    private static void warnPatternBudgetExhausted(long projectId) {
        log.warn("Pattern alarm evaluation exceeded {}s time budget for project {}; skipping remaining pattern checks for this batch",
                Duration.ofNanos(PATTERN_BUDGET_NANOS).toSeconds(), projectId);
    }

    private static String boundedText(LogEntryDto entry) {
        String message = entry.getMessage() == null ? "" : entry.getMessage();
        if (message.length() >= AlarmPatterns.MAX_EVALUATED_CHARS) {
            return message.substring(0, AlarmPatterns.MAX_EVALUATED_CHARS);
        }
        String trace = entry.getStackTrace();
        if (trace == null) {
            return message;
        }
        int remaining = AlarmPatterns.MAX_EVALUATED_CHARS - message.length() - 1;
        if (remaining <= 0) {
            return message + "\n";
        }
        return message + "\n" + (trace.length() <= remaining ? trace : trace.substring(0, remaining));
    }

    private static Duration cooldown(AlarmRule rule) {
        return Duration.ofSeconds(rule.getCooldownSec() == null ? 0 : rule.getCooldownSec());
    }

    private static String abbreviate(String text) {
        if (text == null) {
            return "";
        }
        return text.length() <= 500 ? text : text.substring(0, 500) + "…";
    }
}
