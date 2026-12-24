package com.faultlens.api.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.faultlens.api.model.Alarm;
import com.faultlens.api.model.AlarmStatus;
import com.faultlens.api.repository.AlarmRepository;
import com.faultlens.common.dto.AnalysisResultDto;
import com.faultlens.common.enums.Severity;
import com.faultlens.common.exception.FaultLensException;
import com.faultlens.common.exception.ResourceNotFoundException;
import com.faultlens.common.tenant.TenantContext;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;

class AlarmServiceTest {
    private AlarmRepository repository;
    private AlarmService service;

    @BeforeEach
    void setUp() {
        repository = mock(AlarmRepository.class);
        service = new AlarmService(repository);
        when(repository.save(any(Alarm.class))).thenAnswer(inv -> inv.getArgument(0));
    }

    @Test
    void listReturnsNewestFirstPage() {
        Alarm alarm = alarm(1L, AlarmStatus.ACTIVE);
        alarm.setMessageEn("m in English");
        when(repository.search(eq(9L), eq(AlarmStatus.ACTIVE), eq(Severity.CRITICAL), any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of(alarm), PageRequest.of(0, 20), 41));

        var page = inProject(() -> service.list(AlarmStatus.ACTIVE, "critical", 0, 20));

        ArgumentCaptor<Pageable> pageable = ArgumentCaptor.forClass(Pageable.class);
        verify(repository).search(eq(9L), eq(AlarmStatus.ACTIVE), eq(Severity.CRITICAL), pageable.capture());
        assertThat(pageable.getValue().getSort().getOrderFor("triggeredAt").getDirection())
                .isEqualTo(Sort.Direction.DESC);
        assertThat(page.getContent()).singleElement()
                .satisfies(dto -> {
                    assertThat(dto.getStatus()).isEqualTo(AlarmStatus.ACTIVE);
                    assertThat(dto.getMessageEn()).isEqualTo("m in English");
                });
        assertThat(page.getTotalElements()).isEqualTo(41);
        assertThat(page.getTotalPages()).isEqualTo(3);
    }

    @Test
    void statsCountsPerStatusAndOpenCritical() {
        when(repository.countByProjectIdAndStatus(9L, AlarmStatus.ACTIVE)).thenReturn(4L);
        when(repository.countByProjectIdAndStatus(9L, AlarmStatus.ACKNOWLEDGED)).thenReturn(2L);
        when(repository.countByProjectIdAndStatus(9L, AlarmStatus.RESOLVED)).thenReturn(9L);
        when(repository.countByProjectIdAndStatusInAndSeverity(eq(9L), anyCollection(), eq(Severity.CRITICAL))).thenReturn(3L);

        var stats = inProject(service::stats);

        assertThat(stats.active()).isEqualTo(4);
        assertThat(stats.acknowledged()).isEqualTo(2);
        assertThat(stats.resolved()).isEqualTo(9);
        assertThat(stats.openCritical()).isEqualTo(3);
    }

    @Test
    void acknowledgeMovesActiveAlarmToAcknowledged() {
        when(repository.findByIdAndProjectId(1L, 9L)).thenReturn(Optional.of(alarm(1L, AlarmStatus.ACTIVE)));

        assertThat(inProject(() -> service.acknowledge(1L)).getStatus()).isEqualTo(AlarmStatus.ACKNOWLEDGED);
    }

    @Test
    void acknowledgeRejectsResolvedAlarm() {
        when(repository.findByIdAndProjectId(1L, 9L)).thenReturn(Optional.of(alarm(1L, AlarmStatus.RESOLVED)));

        assertThatThrownBy(() -> inProject(() -> service.acknowledge(1L)))
                .isInstanceOf(FaultLensException.class)
                .hasFieldOrPropertyWithValue("errorCode", "ALARM_ALREADY_RESOLVED");
    }

    @Test
    void resolveSetsStatusAndKeepsFirstResolutionTime() {
        Alarm alarm = alarm(1L, AlarmStatus.ACKNOWLEDGED);
        when(repository.findByIdAndProjectId(1L, 9L)).thenReturn(Optional.of(alarm));

        Instant first = inProject(() -> service.resolveAlarm(1L)).getResolvedAt();
        Instant second = inProject(() -> service.resolveAlarm(1L)).getResolvedAt();

        assertThat(alarm.getStatus()).isEqualTo(AlarmStatus.RESOLVED);
        assertThat(first).isNotNull().isEqualTo(second);
    }

    @Test
    void missingAlarmIsNotFoundForEveryOperation() {
        when(repository.findByIdAndProjectId(99L, 9L)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> inProject(() -> service.resolveAlarm(99L))).isInstanceOf(ResourceNotFoundException.class);
        assertThatThrownBy(() -> inProject(() -> service.acknowledge(99L))).isInstanceOf(ResourceNotFoundException.class);
        assertThatThrownBy(() -> TenantContext.runAs(2L, 9L, () -> service.deleteAlarm(99L)))
                .isInstanceOf(ResourceNotFoundException.class);
        verify(repository, never()).save(any(Alarm.class));
    }

    @Test
    void dispatcherStoresSourceIdNotLogGroupId() {
        AlarmDispatcherService dispatcher = new AlarmDispatcherService(repository, mock(AlarmNotifier.class));
        AnalysisResultDto analysis = new AnalysisResultDto();
        analysis.setId(5L);
        analysis.setLogGroupId(77L);
        analysis.setSourceId(3L);

        TenantContext.runAs(2L, 9L, () -> dispatcher.dispatchAlarm(analysis));

        ArgumentCaptor<Alarm> saved = ArgumentCaptor.forClass(Alarm.class);
        verify(repository).save(saved.capture());
        assertThat(saved.getValue().getWorkspaceId()).isEqualTo(2L);
        assertThat(saved.getValue().getProjectId()).isEqualTo(9L);
        assertThat(saved.getValue().getSourceId()).isEqualTo(3L);
        assertThat(saved.getValue().getStatus()).isEqualTo(AlarmStatus.ACTIVE);
    }

    /** As a request of project 9 runs it. */
    private static <T> T inProject(Supplier<T> work) {
        return TenantContext.runAs(2L, 9L, work);
    }

    private static Alarm alarm(Long id, AlarmStatus status) {
        return Alarm.builder()
                .id(id).ruleName("rule").severity(Severity.CRITICAL).status(status)
                .message("m").triggeredAt(Instant.now()).build();
    }
}
