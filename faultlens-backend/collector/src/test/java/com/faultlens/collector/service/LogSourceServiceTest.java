package com.faultlens.collector.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import com.faultlens.collector.adapter.LocalFilePathPolicy;
import com.faultlens.collector.dto.LogSourceCreateRequest;
import com.faultlens.collector.dto.LogSourceUpdateRequest;
import com.faultlens.collector.mapper.LogSourceMapper;
import com.faultlens.collector.model.LogSource;
import com.faultlens.collector.repository.LogSourceRepository;
import com.faultlens.common.enums.LogSourceType;
import com.faultlens.common.exception.CollectorException;
import com.faultlens.common.exception.ResourceNotFoundException;
import com.faultlens.common.tenant.TenantContext;
import java.util.List;
import java.util.Optional;
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class LogSourceServiceTest {
    private LogSourceRepository repository;
    private CollectorOrchestrator orchestrator;
    private LogSourceMapper mapper;
    private LogSourceService service;
    private LocalFilePathPolicy pathPolicy;

    @BeforeEach
    void setUp() {
        repository = mock(LogSourceRepository.class);
        orchestrator = mock(CollectorOrchestrator.class);
        mapper = mock(LogSourceMapper.class);
        pathPolicy = mock(LocalFilePathPolicy.class);
        service = new LogSourceService(repository, orchestrator, mapper, pathPolicy);
    }

    @Test
    void createSourceStartsStreamWhenEnabled() {
        LogSource source = new LogSource();
        source.setId(1L);
        source.setEnabled(true);

        when(repository.save(any(LogSource.class))).thenReturn(source);

        LogSource result = TenantContext.runAs(4L, 6L, () -> service.create(source));

        assertThat(result).isNotNull();
        verify(repository).save(source);
        verify(orchestrator).startSource(source);
    }

    @Test
    void aNewSourceBelongsToTheCurrentProjectBeforeItIsCollected() {
        LogSource source = new LogSource();
        source.setWorkspaceId(1L);
        source.setProjectId(1L);
        when(repository.save(any(LogSource.class))).thenAnswer(inv -> inv.getArgument(0));

        TenantContext.runAs(4L, 6L, () -> service.create(source));

        verify(orchestrator).startSource(argThat(started ->
                started.getWorkspaceId() == 4L && started.getProjectId() == 6L));
    }

    @Test
    void createSourceDoesNotStartStreamWhenDisabled() {
        LogSource source = new LogSource();
        source.setId(1L);
        source.setEnabled(false);

        when(repository.save(any(LogSource.class))).thenReturn(source);

        LogSource result = TenantContext.runAs(4L, 6L, () -> service.create(source));

        assertThat(result).isNotNull();
        verify(repository).save(source);
        verify(orchestrator, never()).startSource(any());
    }

    @Test
    void createFromRequestDelegatesToMapperAndSave() {
        LogSourceCreateRequest request = new LogSourceCreateRequest();
        LogSource source = new LogSource();
        source.setId(1L);
        source.setEnabled(true);

        when(mapper.toEntity(request)).thenReturn(source);
        when(repository.save(source)).thenReturn(source);

        LogSource result = TenantContext.runAs(4L, 6L, () -> service.create(request));

        assertThat(result).isNotNull();
        verify(mapper).toEntity(request);
        verify(orchestrator).startSource(source);
    }

    @Test
    void getThrowsResourceNotFoundExceptionWhenNotFound() {
        when(repository.findByIdAndProjectId(1L, 6L)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> inProject(() -> service.get(1L)))
                .isInstanceOf(ResourceNotFoundException.class)
                .hasMessageContaining("Log source not found: 1");
    }

    @Test
    void getReturnsSourceWhenFound() {
        LogSource source = new LogSource();
        source.setId(1L);
        when(repository.findByIdAndProjectId(1L, 6L)).thenReturn(Optional.of(source));

        LogSource result = inProject(() -> service.get(1L));

        assertThat(result).isEqualTo(source);
    }

    @Test
    void deleteStopsSourceAndDeletesFromRepository() {
        LogSource source = new LogSource();
        source.setId(1L);
        when(repository.findByIdAndProjectId(1L, 6L)).thenReturn(Optional.of(source));

        inProject(() -> {
            service.delete(1L);
            return null;
        });

        verify(orchestrator).stopSource(source);
        verify(repository).deleteByIdAndProjectId(1L, 6L);
    }

    @Test
    void deletingASourceOfAnotherProjectDoesNotStopItsCollection() {
        LogSource foreign = new LogSource();
        foreign.setId(1L);
        when(repository.findByIdAndProjectId(1L, 7L)).thenReturn(Optional.of(foreign));

        assertThatThrownBy(() -> inProject(() -> {
            service.delete(1L);
            return null;
        })).isInstanceOf(ResourceNotFoundException.class);

        verifyNoInteractions(orchestrator);
        verify(repository, never()).deleteByIdAndProjectId(any(), any());
    }

    @Test
    void enableSetsEnabledAndStartsSource() {
        LogSource source = new LogSource();
        source.setId(1L);
        source.setEnabled(false);

        when(repository.findByIdAndProjectId(1L, 6L)).thenReturn(Optional.of(source));
        when(repository.save(any(LogSource.class))).thenAnswer(inv -> inv.getArgument(0));

        LogSource result = inProject(() -> service.enable(1L));

        assertThat(result.isEnabled()).isTrue();
        verify(orchestrator).startSource(source);
    }

    @Test
    void disableSetsDisabledAndStopsSource() {
        LogSource source = new LogSource();
        source.setId(1L);
        source.setEnabled(true);

        when(repository.findByIdAndProjectId(1L, 6L)).thenReturn(Optional.of(source));
        when(repository.save(any(LogSource.class))).thenAnswer(inv -> inv.getArgument(0));

        LogSource result = inProject(() -> service.disable(1L));

        assertThat(result.isEnabled()).isFalse();
        verify(orchestrator).stopSource(source);
    }

    @Test
    void testConnectionDelegatesToOrchestrator() {
        LogSource source = new LogSource();
        source.setId(1L);
        when(repository.findByIdAndProjectId(1L, 6L)).thenReturn(Optional.of(source));
        when(orchestrator.testSource(source)).thenReturn(true);

        boolean result = inProject(() -> service.testConnection(1L));

        assertThat(result).isTrue();
        verify(orchestrator).testSource(source);
    }

    @Test
    void updateKeepsStoredSecretWhenClientSendsMaskBack() {
        LogSource existing = LogSource.builder()
                .id(7L).name("ssh").type(LogSourceType.SSH)
                .config("{\"host\":\"10.0.0.5\",\"username\":\"deploy\",\"password\":\"s3cret!\"}")
                .enabled(false).build();
        when(repository.findByIdAndProjectId(7L, 6L)).thenReturn(Optional.of(existing));
        when(repository.save(any(LogSource.class))).thenAnswer(inv -> inv.getArgument(0));
        doCallRealMethod().when(mapper).updateEntity(any(LogSource.class), any(LogSourceUpdateRequest.class));

        inProject(() -> service.update(7L, LogSourceUpdateRequest.builder()
                .name("ssh").type(LogSourceType.SSH).enabled(false)
                .config("{\"host\":\"10.0.0.6\",\"username\":\"deploy\",\"password\":\"••••••••\"}")
                .build()));

        assertThat(existing.getConfig()).contains("\"password\":\"s3cret!\"").contains("10.0.0.6");
    }

    @Test
    void updateStoresNewSecretWhenClientSendsOne() {
        LogSource existing = LogSource.builder()
                .id(7L).name("ssh").type(LogSourceType.SSH)
                .config("{\"password\":\"old\"}").enabled(false).build();
        when(repository.findByIdAndProjectId(7L, 6L)).thenReturn(Optional.of(existing));
        when(repository.save(any(LogSource.class))).thenAnswer(inv -> inv.getArgument(0));
        doCallRealMethod().when(mapper).updateEntity(any(LogSource.class), any(LogSourceUpdateRequest.class));

        inProject(() -> service.update(7L, LogSourceUpdateRequest.builder()
                .name("ssh").type(LogSourceType.SSH).enabled(false)
                .config("{\"password\":\"new-secret\"}").build()));

        assertThat(existing.getConfig()).contains("new-secret").doesNotContain("old");
    }

    @Test
    void createRejectsLocalFileOutsideAllowedDirectories() {
        when(pathPolicy.requireAllowed("/etc/passwd"))
                .thenThrow(new CollectorException("outside", "LOCAL_FILE_PATH_NOT_ALLOWED"));
        LogSource source = LogSource.builder()
                .name("passwd").type(LogSourceType.LOCAL_FILE)
                .config("{\"logFilePath\":\"/etc/passwd\"}").enabled(true).build();

        assertThatThrownBy(() -> service.create(source))
                .isInstanceOf(CollectorException.class)
                .hasFieldOrPropertyWithValue("errorCode", "LOCAL_FILE_PATH_NOT_ALLOWED");
        verify(repository, never()).save(any());
        verify(orchestrator, never()).startSource(any());
    }

    @Test
    void createDoesNotCheckPathPolicyForOtherSourceTypes() {
        LogSource source = LogSource.builder()
                .name("docker").type(LogSourceType.DOCKER).config("{}").enabled(false).build();
        when(repository.save(source)).thenReturn(source);

        TenantContext.runAs(4L, 6L, () -> service.create(source));

        verifyNoInteractions(pathPolicy);
    }

    /** As a request of project 6 runs it. */
    private static <T> T inProject(Supplier<T> work) {
        return TenantContext.runAs(4L, 6L, work);
    }
}
