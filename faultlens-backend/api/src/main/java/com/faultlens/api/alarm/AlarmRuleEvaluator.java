package com.faultlens.api.alarm;

import com.faultlens.api.alarm.AlarmRuleCache.CompiledRule;
import com.faultlens.api.model.AlarmRule;
import com.faultlens.api.model.AlarmRuleType;
import com.faultlens.api.service.AlarmDispatcherService;
import com.faultlens.common.dto.LogEntryDto;
import com.faultlens.common.tenant.TenantContext;
import com.faultlens.processor.event.LogGroupCreatedEvent;
import com.faultlens.processor.event.LogGroupRegressedEvent;
import com.faultlens.processor.event.LogProcessedEvent;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.OptionalLong;
import java.util.regex.Pattern;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

/** Evaluates compiled rules for the project whose processor transaction emitted each event. */
@Slf4j
@Component
public class AlarmRuleEvaluator {
    private final AlarmRuleCache ruleCache;
    private final RuleWindowCounter windowCounter;
    private final AlarmDeduplicator deduplicator;
    private final AlarmDispatcherService dispatcher;

    public AlarmRuleEvaluator(AlarmRuleCache ruleCache, RuleWindowCounter windowCounter,
                              AlarmDeduplicator deduplicator, AlarmDispatcherService dispatcher) {
        this.ruleCache = ruleCache;
        this.windowCounter = windowCounter;
        this.deduplicator = deduplicator;
        this.dispatcher = dispatcher;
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
        for (CompiledRule compiled : current) {
            try {
                switch (compiled.rule().getType()) {
                    case THRESHOLD -> evaluateThreshold(projectId, compiled.rule(), entries);
                    case PATTERN -> evaluatePattern(projectId, compiled, entries);
                    case NEW_GROUP, REGRESSION -> {
                        // Those rule types are evaluated by their group lifecycle callbacks.
                    }
                }
            } catch (RuntimeException ex) {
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
                            "Yeni hata grubu (Grup ID: %d)\n%s".formatted(event.groupId(), abbreviate(event.firstMessage())));
                }
            } catch (RuntimeException ex) {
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
                            "Çözülmüş hata grubu tekrar görüldü (Grup ID: %d, %d. regresyon)\n%s".formatted(
                                    event.groupId(), event.regressionCount(), abbreviate(event.firstMessage())));
                }
            } catch (RuntimeException ex) {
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
                    "Eşik aşıldı: son %d sn içinde %d kayıt (eşik %d, seviye ≥ %s)".formatted(
                            rule.getWindowSec(), count.getAsLong(), rule.getThreshold(), rule.getSeverity()));
        }
    }

    private void evaluatePattern(long projectId, CompiledRule compiled, List<LogEntryDto> entries) {
        AlarmRule rule = compiled.rule();
        Pattern pattern = compiled.pattern();
        if (pattern == null) {
            return;
        }
        for (LogEntryDto entry : entries) {
            if (!rule.appliesTo(entry.getSourceId()) || !rule.accepts(entry.getSeverity())) {
                continue;
            }
            String text = entry.getMessage() == null ? "" : entry.getMessage();
            if (entry.getStackTrace() != null) {
                text = text + "\n" + entry.getStackTrace();
            }
            if (!pattern.matcher(text).find()) {
                continue;
            }
            String matchScope = entry.getGroupId() == null ? "entry:" + entry.getId() : "group:" + entry.getGroupId();
            if (deduplicator.tryAcquire(projectId, "rule:" + rule.getId() + ":" + matchScope, cooldown(rule))) {
                dispatcher.raiseForRule(rule, entry.getSeverity(), entry.getSourceId(),
                        "Desen eşleşti: /%s/ (Grup ID: %s)\n%s".formatted(rule.getPattern(), entry.getGroupId(),
                                abbreviate(entry.getMessage())));
            }
        }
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
