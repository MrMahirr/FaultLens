package com.faultlens.api.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.faultlens.api.model.Alarm;
import com.faultlens.api.model.AlarmChannel;
import com.faultlens.api.model.AlarmRule;
import com.faultlens.api.model.AlarmStatus;
import com.faultlens.api.repository.AlarmRepository;
import com.faultlens.common.dto.AnalysisResultDto;
import com.faultlens.common.enums.Severity;
import com.faultlens.common.tenant.TenantContext;
import java.util.EnumSet;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;

class AlarmDispatcherServiceTest {
    private AlarmRepository alarmRepository;
    private AlarmNotifier notifier;
    private AlarmDispatcherService dispatcher;

    @BeforeEach
    void setUp() {
        alarmRepository = mock(AlarmRepository.class);
        notifier = mock(AlarmNotifier.class);
        when(alarmRepository.save(any(Alarm.class))).thenAnswer(inv -> inv.getArgument(0));
        dispatcher = new AlarmDispatcherService(alarmRepository, notifier);
    }

    @Test
    void savesAnActiveAlarmCarryingTheAnalysisSource() {
        dispatch(0.9);

        Alarm alarm = savedAlarm();
        assertThat(alarm.getSourceId()).as("regression: used to receive the log group id").isEqualTo(5L);
        assertThat(alarm.getWorkspaceId()).isEqualTo(1L);
        assertThat(alarm.getProjectId()).isEqualTo(2L);
        assertThat(alarm.getRuleId()).isEqualTo("AI_ANALYSIS");
        assertThat(alarm.getStatus()).isEqualTo(AlarmStatus.ACTIVE);
        assertThat(alarm.getTriggeredAt()).isNotNull();
        assertThat(alarm.getMessage())
                .contains("Grup ID: 42")
                .contains("Kök Neden: DB down")
                .contains("Öneri: restart pool")
                .contains("%90");
    }

    @Test
    void severityIsCriticalOnlyAboveEightyPercentConfidence() {
        dispatch(0.81);
        dispatch(0.8);
        dispatch(null);

        ArgumentCaptor<Alarm> captor = ArgumentCaptor.forClass(Alarm.class);
        verify(alarmRepository, times(3)).save(captor.capture());
        assertThat(captor.getAllValues()).extracting(Alarm::getSeverity).containsExactly(Severity.CRITICAL, Severity.ERROR, Severity.ERROR);
        assertThat(captor.getAllValues().get(2).getMessage()).contains("%0");
    }

    @Test
    void storesTheAlarmBeforeHandingNotificationsToTheAsyncNotifier() {
        dispatch(0.5);

        InOrder order = inOrder(alarmRepository, notifier);
        order.verify(alarmRepository).save(any(Alarm.class));
        order.verify(notifier).notifyProject(eq(2L), argThat(notification ->
                        notification.title().equals(AlarmDispatcherService.TITLE)
                                && notification.message().contains("Grup ID: 42")),
                eq(EnumSet.allOf(AlarmChannel.class)));
    }

    @Test
    void rejectsARuleFromAnotherProject() {
        AlarmRule rule = AlarmRule.builder().id(4L).name("foreign").projectId(3L).workspaceId(1L).build();
        assertThatThrownBy(() -> TenantContext.runAs(1L, 2L,
                () -> dispatcher.raiseForRule(rule, Severity.ERROR, 9L, "foreign")))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void requiresScopeBeforeCreatingAnAlarm() {
        assertThatThrownBy(() -> dispatcher.dispatchAlarm(analysis(0.5)))
                .isInstanceOf(IllegalStateException.class);
    }

    private void dispatch(Double confidence) {
        TenantContext.runAs(1L, 2L, () -> dispatcher.dispatchAlarm(analysis(confidence)));
    }

    private Alarm savedAlarm() {
        ArgumentCaptor<Alarm> captor = ArgumentCaptor.forClass(Alarm.class);
        verify(alarmRepository).save(captor.capture());
        return captor.getValue();
    }

    private static AnalysisResultDto analysis(Double confidence) {
        return AnalysisResultDto.builder()
                .id(99L)
                .logGroupId(42L)
                .sourceId(5L)
                .rootCause("DB down")
                .suggestion("restart pool")
                .confidenceScore(confidence)
                .engineType("RULE_BASED")
                .build();
    }
}
