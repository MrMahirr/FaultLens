package com.faultlens.api.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.faultlens.api.alarm.AlarmRulesChangedEvent;
import com.faultlens.api.dto.AlarmRuleDtos.AlarmRuleRequest;
import com.faultlens.api.model.AlarmChannel;
import com.faultlens.api.model.AlarmRule;
import com.faultlens.api.model.AlarmRuleType;
import com.faultlens.api.repository.AlarmRuleRepository;
import com.faultlens.api.repository.UserAccountRepository;
import com.faultlens.api.security.Actor;
import com.faultlens.collector.repository.LogSourceRepository;
import com.faultlens.common.enums.Severity;
import com.faultlens.common.exception.FaultLensException;
import com.faultlens.common.exception.ResourceNotFoundException;
import com.faultlens.common.tenant.TenantContext;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.ApplicationEventPublisher;

class AlarmRuleServiceTest {
    private static final Actor ADMIN = new Actor(1L, "admin");
    private AlarmRuleRepository repository;
    private ApplicationEventPublisher events;
    private LogSourceRepository sources;
    private UserAccountRepository users;
    private AlarmRuleService service;

    @BeforeEach
    void setUp() {
        repository = mock(AlarmRuleRepository.class);
        events = mock(ApplicationEventPublisher.class);
        sources = mock(LogSourceRepository.class);
        users = mock(UserAccountRepository.class);
        when(repository.save(any(AlarmRule.class))).thenAnswer(inv -> {
            AlarmRule rule = inv.getArgument(0);
            if (rule.getId() == null) {
                rule.setId(1L);
            }
            return rule;
        });
        service = new AlarmRuleService(repository, sources, new AccountNames(users), events, projectId -> { });
    }

    @Test
    void createsAThresholdRuleWithDefaultsAndAnnouncesTheChange() {
        when(sources.findIdsInProject(1L, Set.of(3L))).thenReturn(List.of(3L));
        var created = TenantContext.runAs(1L, 1L, () -> service.create(new AlarmRuleRequest("Hata patlaması",
                AlarmRuleType.THRESHOLD, Severity.ERROR,
                300, 50, "ignored for threshold", List.of(3L, 3L), null, null, null), ADMIN));

        assertThat(created.windowSec()).isEqualTo(300);
        assertThat(created.threshold()).isEqualTo(50);
        assertThat(created.pattern()).as("not kept for other types").isNull();
        assertThat(created.sourceIds()).containsExactly(3L);
        assertThat(created.channels()).containsExactly(AlarmChannel.IN_APP);
        assertThat(created.cooldownSec()).isEqualTo(900);
        assertThat(created.enabled()).isTrue();
        assertThat(created.createdBy()).isEqualTo("admin");
        ArgumentCaptor<AlarmRulesChangedEvent> changed = ArgumentCaptor.forClass(AlarmRulesChangedEvent.class);
        verify(events).publishEvent(changed.capture());
        assertThat(changed.getValue().projectId()).isEqualTo(1L);
    }

    @Test
    void aNewRuleBelongsToTheCurrentProject() {
        TenantContext.runAs(4L, 6L, () -> service.create(new AlarmRuleRequest("r", AlarmRuleType.NEW_GROUP,
                Severity.ERROR, null, null, null, null, null, null, null), ADMIN));

        ArgumentCaptor<AlarmRule> saved = ArgumentCaptor.forClass(AlarmRule.class);
        verify(repository).save(saved.capture());
        assertThat(saved.getValue().getWorkspaceId()).isEqualTo(4L);
        assertThat(saved.getValue().getProjectId()).isEqualTo(6L);
        verify(events).publishEvent(new AlarmRulesChangedEvent(6L));
    }

    @Test
    void withoutAProjectNoRuleIsStored() {
        assertThatThrownBy(() -> service.create(new AlarmRuleRequest("r", AlarmRuleType.NEW_GROUP, Severity.ERROR,
                null, null, null, null, null, null, null), ADMIN)).isInstanceOf(IllegalStateException.class);
        verify(repository, never()).save(any());
    }

    @Test
    void thresholdRulesNeedWindowAndThreshold() {
        assertThatThrownBy(() -> service.create(new AlarmRuleRequest("x", AlarmRuleType.THRESHOLD, Severity.ERROR,
                null, 5, null, null, null, null, null), ADMIN))
                .isInstanceOf(FaultLensException.class)
                .hasFieldOrPropertyWithValue("errorCode", "INVALID_ALARM_RULE");
        verify(repository, never()).save(any());
    }

    @Test
    void patternRulesNeedAValidRegex() {
        assertThatThrownBy(() -> service.create(new AlarmRuleRequest("x", AlarmRuleType.PATTERN, Severity.ERROR,
                null, null, "Connection (refused", null, null, null, null), ADMIN))
                .isInstanceOf(FaultLensException.class)
                .hasMessageContaining("Invalid pattern");
        assertThatThrownBy(() -> service.create(new AlarmRuleRequest("x", AlarmRuleType.PATTERN, Severity.ERROR,
                null, null, "  ", null, null, null, null), ADMIN))
                .isInstanceOf(FaultLensException.class);
    }

    @Test
    void togglingAndDeletingAnnounceTheChange() {
        AlarmRule rule = AlarmRule.builder().id(5L).workspaceId(1L).projectId(3L).name("r")
                .type(AlarmRuleType.NEW_GROUP).severity(Severity.ERROR).build();
        when(repository.findByIdAndProjectId(5L, 3L)).thenReturn(Optional.of(rule));
        when(repository.deleteByIdAndProjectId(5L, 3L)).thenReturn(1);

        TenantContext.runAs(1L, 3L, () -> {
            assertThat(service.setEnabled(5L, false).enabled()).isFalse();
            service.delete(5L);
        });

        verify(repository).deleteByIdAndProjectId(5L, 3L);
        ArgumentCaptor<AlarmRulesChangedEvent> changed = ArgumentCaptor.forClass(AlarmRulesChangedEvent.class);
        verify(events, times(2)).publishEvent(changed.capture());
        assertThat(changed.getAllValues()).extracting(AlarmRulesChangedEvent::projectId).containsOnly(3L);
    }

    @Test
    void unknownRuleIsNotFound() {
        when(repository.findByIdAndProjectId(9L, 3L)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> TenantContext.runAs(1L, 3L, () -> service.get(9L)))
                .isInstanceOf(ResourceNotFoundException.class);
        assertThatThrownBy(() -> TenantContext.runAs(1L, 3L, () -> service.delete(9L)))
                .isInstanceOf(ResourceNotFoundException.class);
        verify(events, never()).publishEvent(any());
    }

    @Test
    void sourcesOutsideTheProjectAreRefusedBeforeAnythingIsStored() {
        when(sources.findIdsInProject(3L, Set.of(7L, 8L))).thenReturn(List.of(7L));

        assertThatThrownBy(() -> TenantContext.runAs(1L, 3L, () -> service.create(newGroupRule(List.of(7L, 8L)), ADMIN)))
                .isInstanceOf(ResourceNotFoundException.class)
                .hasFieldOrPropertyWithValue("errorCode", "SOURCE_NOT_FOUND");
        verify(repository, never()).save(any());
    }

    @Test
    void aDeletedSourceOnARuleDoesNotBlockOtherChanges() {
        AlarmRule rule = AlarmRule.builder().id(5L).workspaceId(1L).projectId(3L).name("r")
                .type(AlarmRuleType.NEW_GROUP).severity(Severity.ERROR).sourceIds(new ArrayList<>(List.of(7L))).build();
        when(repository.findByIdAndProjectId(5L, 3L)).thenReturn(Optional.of(rule));

        var updated = TenantContext.runAs(1L, 3L, () -> service.update(5L, newGroupRule(List.of(7L))));

        assertThat(updated.sourceIds()).containsExactly(7L);
        assertThatThrownBy(() -> TenantContext.runAs(1L, 3L, () -> service.update(5L, newGroupRule(List.of(7L, 8L)))))
                .isInstanceOf(ResourceNotFoundException.class);
        assertThat(rule.getSourceIds()).containsExactly(7L);
    }

    private static AlarmRuleRequest newGroupRule(List<Long> sourceIds) {
        return new AlarmRuleRequest("r", AlarmRuleType.NEW_GROUP, Severity.ERROR,
                null, null, null, sourceIds, null, null, null);
    }
}
