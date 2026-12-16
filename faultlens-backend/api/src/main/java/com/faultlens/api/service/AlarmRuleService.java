package com.faultlens.api.service;

import com.faultlens.api.alarm.AlarmRulesChangedEvent;
import com.faultlens.api.dto.AlarmRuleDtos.AlarmRuleRequest;
import com.faultlens.api.dto.AlarmRuleDtos.AlarmRuleResponse;
import com.faultlens.api.model.AlarmChannel;
import com.faultlens.api.model.AlarmRule;
import com.faultlens.api.model.AlarmRuleType;
import com.faultlens.api.repository.AlarmRuleRepository;
import com.faultlens.api.security.Actor;
import com.faultlens.collector.repository.LogSourceRepository;
import com.faultlens.common.exception.FaultLensException;
import com.faultlens.common.exception.ResourceNotFoundException;
import com.faultlens.common.tenant.ProjectLiveness;
import com.faultlens.common.tenant.TenantContext;
import com.faultlens.common.tenant.TenantScope;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * CRUD for alarm rules, with the type-specific validation bean validation cannot express.
 * Changes mark the project's cached rules stale for the next processing event.
 */
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class AlarmRuleService {
    private final AlarmRuleRepository repository;
    private final LogSourceRepository sources;
    private final AccountNames accountNames;
    private final ApplicationEventPublisher events;
    private final ProjectLiveness projects;

    public List<AlarmRuleResponse> list() {
        List<AlarmRule> rules = repository.findByProjectIdOrderByCreatedAtDesc(TenantContext.requireProjectId());
        AccountNames.Names names = accountNames.of(rules.stream().map(AlarmRule::getCreatedByUserId).toList());
        return rules.stream().map(rule -> toResponse(rule, names)).toList();
    }

    public AlarmRuleResponse get(Long id) {
        return toResponse(find(id));
    }

    @Transactional
    public AlarmRuleResponse create(AlarmRuleRequest request, Actor creator) {
        Instant now = Instant.now();
        AlarmRule rule = new AlarmRule();
        rule.setCreatedBy(creator.name());
        rule.setCreatedByUserId(creator.userId());
        rule.setCreatedAt(now);
        requireSourcesOfProject(request.sourceIds(), rule.getSourceIds());
        apply(rule, request);
        TenantScope tenant = TenantContext.requireProjectScope();
        projects.requireLive(tenant.projectId());
        rule.setWorkspaceId(tenant.workspaceId());
        rule.setProjectId(tenant.projectId());
        rule.setUpdatedAt(now);
        AlarmRule savedRule = repository.save(rule);
        AlarmRuleResponse saved = toResponse(savedRule);
        events.publishEvent(new AlarmRulesChangedEvent(savedRule.getProjectId()));
        return saved;
    }

    @Transactional
    public AlarmRuleResponse update(Long id, AlarmRuleRequest request) {
        AlarmRule rule = find(id);
        requireSourcesOfProject(request.sourceIds(), rule.getSourceIds());
        apply(rule, request);
        projects.requireLive(rule.getProjectId());
        rule.setUpdatedAt(Instant.now());
        AlarmRuleResponse saved = toResponse(repository.save(rule));
        events.publishEvent(new AlarmRulesChangedEvent(rule.getProjectId()));
        return saved;
    }

    @Transactional
    public AlarmRuleResponse setEnabled(Long id, boolean enabled) {
        AlarmRule rule = find(id);
        if (enabled) {
            projects.requireLive(rule.getProjectId());
        }
        rule.setEnabled(enabled);
        rule.setUpdatedAt(Instant.now());
        AlarmRuleResponse saved = toResponse(repository.save(rule));
        events.publishEvent(new AlarmRulesChangedEvent(rule.getProjectId()));
        return saved;
    }

    /**
     * Deletes the rule; alarms it raised keep their history (alarm_rule_id → NULL).
     */
    @Transactional
    public void delete(Long id) {
        long projectId = TenantContext.requireProjectId();
        if (repository.deleteByIdAndProjectId(id, projectId) == 0) {
            throw notFound(id);
        }
        events.publishEvent(new AlarmRulesChangedEvent(projectId));
    }

    /** A rule of another project is as unknown as one that does not exist. */
    private AlarmRule find(Long id) {
        return repository.findByIdAndProjectId(id, TenantContext.requireProjectId()).orElseThrow(() -> notFound(id));
    }

    private static ResourceNotFoundException notFound(Long id) {
        return new ResourceNotFoundException("Alarm rule not found: " + id, "ALARM_RULE_NOT_FOUND");
    }

    /**
     * The sources a request adds to a rule must exist in the project (404 SOURCE_NOT_FOUND); one of
     * another project does not exist for the caller. Sources the rule already has are not checked
     * again: one that was deleted meanwhile must not block every other change of the rule.
     */
    private void requireSourcesOfProject(Collection<Long> requested, Collection<Long> present) {
        Set<Long> added = new HashSet<>(requested == null ? Set.of() : requested);
        added.removeAll(present);
        if (added.isEmpty()) {
            return;
        }
        added.removeAll(sources.findIdsInProject(TenantContext.requireProjectId(), added));
        if (!added.isEmpty()) {
            throw new ResourceNotFoundException("Source not found", "SOURCE_NOT_FOUND");
        }
    }

    private static void apply(AlarmRule rule, AlarmRuleRequest request) {
        AlarmRuleType type = request.type();
        rule.setName(request.name().trim());
        rule.setType(type);
        rule.setSeverity(request.severity());
        rule.setWindowSec(null);
        rule.setThreshold(null);
        rule.setPattern(null);
        switch (type) {
            case THRESHOLD -> {
                if (request.windowSec() == null || request.threshold() == null) {
                    throw new FaultLensException("THRESHOLD rules need window_sec and threshold", "INVALID_ALARM_RULE");
                }
                rule.setWindowSec(request.windowSec());
                rule.setThreshold(request.threshold());
            }
            case PATTERN -> {
                if (request.pattern() == null || request.pattern().isBlank()) {
                    throw new FaultLensException("PATTERN rules need a pattern", "INVALID_ALARM_RULE");
                }
                try {
                    Pattern.compile(request.pattern());
                } catch (PatternSyntaxException ex) {
                    throw new FaultLensException("Invalid pattern: " + ex.getDescription(), "INVALID_ALARM_RULE");
                }
                rule.setPattern(request.pattern());
            }
            case NEW_GROUP, REGRESSION -> {
                // severity and sources only
            }
        }
        rule.setSourceIds(request.sourceIds() == null ? new ArrayList<>()
                : new ArrayList<>(new LinkedHashSet<>(request.sourceIds())));
        List<AlarmChannel> channels = request.channels() == null || request.channels().isEmpty()
                ? List.of(AlarmChannel.IN_APP) : List.copyOf(new LinkedHashSet<>(request.channels()));
        rule.setChannels(new ArrayList<>(channels));
        rule.setCooldownSec(request.cooldownSec() == null ? 900 : request.cooldownSec());
        rule.setEnabled(request.enabled() == null || request.enabled());
    }

    private AlarmRuleResponse toResponse(AlarmRule rule) {
        return toResponse(rule, accountNames.of(Collections.singleton(rule.getCreatedByUserId())));
    }

    private static AlarmRuleResponse toResponse(AlarmRule rule, AccountNames.Names names) {
        return new AlarmRuleResponse(rule.getId(), rule.getName(), rule.getType(), rule.getSeverity(),
                rule.getWindowSec(), rule.getThreshold(), rule.getPattern(), List.copyOf(rule.getSourceIds()),
                List.copyOf(rule.getChannels()), rule.getCooldownSec(), rule.isEnabled(),
                names.show(rule.getCreatedByUserId(), rule.getCreatedBy()),
                names.isDeleted(rule.getCreatedByUserId(), rule.getCreatedBy()),
                rule.getCreatedAt(), rule.getUpdatedAt());
    }
}
