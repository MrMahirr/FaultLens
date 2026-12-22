package com.faultlens.collector.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import com.faultlens.collector.adapter.ConnectionTestResult;
import com.faultlens.collector.adapter.LocalFilePathPolicy;
import com.faultlens.collector.adapter.SshSourceConfig;
import com.faultlens.collector.adapter.SshTargetPolicy;
import com.faultlens.collector.dto.LogSourceCreateRequest;
import com.faultlens.collector.dto.LogSourceUpdateRequest;
import com.faultlens.collector.mapper.LogSourceMapper;
import com.faultlens.collector.mapper.SourceConfigSecrets;
import com.faultlens.collector.model.LogSource;
import com.faultlens.collector.repository.LogSourceRepository;
import com.faultlens.common.enums.LogSourceType;
import com.faultlens.common.exception.CollectorException;
import com.faultlens.common.exception.ConflictException;
import com.faultlens.common.exception.ForbiddenException;
import com.faultlens.common.exception.ResourceNotFoundException;
import com.faultlens.common.tenant.HostSourcePermissions;
import com.faultlens.common.tenant.TenantContext;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.AbstractPlatformTransactionManager;
import org.springframework.transaction.support.DefaultTransactionStatus;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

class LogSourceServiceTest {
    private static final String VALID_FP = "SHA256:47DEQpj8HBSa+/TImW+5JCeuQeRkm5NMpJWZG3hSuFU";
    private static final String OTHER_FP = "SHA256:9f86d081884c7d659a2feaa0c55ad015a3bf4f1b2b0";
    private static final String SAMPLE_PEM =
            "-----BEGIN OPENSSH PRIVATE KEY-----\\nKEYBODY\\n-----END OPENSSH PRIVATE KEY-----";

    private LogSourceRepository repository;
    private CollectorOrchestrator orchestrator;
    private LogSourceMapper mapper;
    private LogSourceService service;
    private LocalFilePathPolicy pathPolicy;
    private SshTargetPolicy sshTargetPolicy;
    private HostSourcePermissions permissions;

    @BeforeEach
    void setUp() {
        repository = mock(LogSourceRepository.class);
        orchestrator = mock(CollectorOrchestrator.class);
        mapper = mock(LogSourceMapper.class);
        pathPolicy = mock(LocalFilePathPolicy.class);
        sshTargetPolicy = mock(SshTargetPolicy.class);
        permissions = mock(HostSourcePermissions.class);
        service = new LogSourceService(repository, orchestrator, mapper, pathPolicy, sshTargetPolicy,
                new NoDatabaseTransactionManager(), projectId -> { }, permissions, workspaceId -> { });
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

    /** Not a stop and a start: those would lose the lines in between. */
    @Test
    void anEditRestartsTheSource() {
        LogSource source = LogSource.builder().id(1L).name("app").type(LogSourceType.HTTP).config("{}").enabled(true).build();
        when(repository.findByIdAndProjectId(1L, 6L)).thenReturn(Optional.of(source));
        when(repository.save(any(LogSource.class))).thenAnswer(inv -> inv.getArgument(0));

        inProject(() -> service.update(1L, LogSourceUpdateRequest.builder()
                .name("renamed").type(LogSourceType.HTTP).config("{}").enabled(true).build()));

        verify(orchestrator).restartSource(source);
        verifyNoMoreInteractions(orchestrator);
    }

    @Test
    void testConnectionLoadsInReadOnlyTransactionAndRunsNetworkTestOutsideIt() {
        LogSource source = new LogSource();
        source.setId(1L);
        source.setEnabled(true);
        AtomicBoolean repoCalledInTx = new AtomicBoolean(false);
        AtomicBoolean testCalledInTx = new AtomicBoolean(true);

        when(repository.findByIdAndProjectId(1L, 6L)).thenAnswer(inv -> {
            repoCalledInTx.set(TransactionSynchronizationManager.isActualTransactionActive());
            return Optional.of(source);
        });
        when(orchestrator.testSource(source)).thenAnswer(inv -> {
            testCalledInTx.set(TransactionSynchronizationManager.isActualTransactionActive());
            return true;
        });

        boolean result = inProject(() -> service.testConnection(1L));

        assertThat(result).isTrue();
        assertThat(repoCalledInTx.get()).isTrue();
        assertThat(testCalledInTx.get()).isFalse();
        verify(orchestrator).resumeIfHalted(source);
    }

    @Test
    void updateKeepsStoredSecretWhenTargetIsUnchangedAndClientSendsMaskBack() {
        LogSource existing = LogSource.builder()
                .id(7L).name("ssh").type(LogSourceType.SSH)
                .config("{\"host\":\"93.184.216.34\",\"port\":\"22\",\"username\":\"deploy\",\"password\":\"s3cret!\","
                        + "\"hostKeyFingerprint\":\"" + VALID_FP + "\",\"mode\":\"file\",\"logFilePath\":\"/var/log/a.log\"}")
                .enabled(false).build();
        when(repository.findByIdAndProjectId(7L, 6L)).thenReturn(Optional.of(existing));
        when(repository.save(any(LogSource.class))).thenAnswer(inv -> inv.getArgument(0));
        doCallRealMethod().when(mapper).updateEntity(any(LogSource.class), any(LogSourceUpdateRequest.class));

        inProject(() -> service.update(7L, LogSourceUpdateRequest.builder()
                .name("ssh").type(LogSourceType.SSH).enabled(false)
                .config("{\"host\":\"93.184.216.34\",\"port\":\"22\",\"username\":\"deploy\",\"password\":\"••••••••\","
                        + "\"hostKeyFingerprint\":\"" + VALID_FP + "\",\"mode\":\"file\",\"logFilePath\":\"/var/log/b.log\"}")
                .build()));

        assertThat(existing.getConfig()).contains("\"password\":\"s3cret!\"").contains("/var/log/b.log");
    }

    @Test
    void updateRejectsMaskedSecretWhenTargetChanges() {
        when(permissions.allowed(4L)).thenReturn(true);
        LogSource existing = LogSource.builder()
                .id(7L).workspaceId(4L).projectId(6L).name("ssh").type(LogSourceType.SSH)
                .config("{\"host\":\"93.184.216.34\",\"port\":\"22\",\"username\":\"deploy\",\"password\":\"s3cret!\","
                        + "\"hostKeyFingerprint\":\"" + VALID_FP + "\",\"mode\":\"file\",\"logFilePath\":\"/var/log/app.log\"}")
                .enabled(false).build();
        when(repository.findByIdAndProjectId(7L, 6L)).thenReturn(Optional.of(existing));

        List<LogSourceUpdateRequest> retargeted = List.of(
                // changed host
                LogSourceUpdateRequest.builder().name("ssh").type(LogSourceType.SSH).enabled(false)
                        .config("{\"host\":\"attacker.example\",\"port\":\"22\",\"username\":\"deploy\",\"password\":\"••••••••\","
                                + "\"hostKeyFingerprint\":\"" + VALID_FP + "\",\"mode\":\"file\",\"logFilePath\":\"/var/log/app.log\"}")
                        .build(),
                // changed port
                LogSourceUpdateRequest.builder().name("ssh").type(LogSourceType.SSH).enabled(false)
                        .config("{\"host\":\"93.184.216.34\",\"port\":\"2222\",\"username\":\"deploy\",\"password\":\"••••••••\","
                                + "\"hostKeyFingerprint\":\"" + VALID_FP + "\",\"mode\":\"file\",\"logFilePath\":\"/var/log/app.log\"}")
                        .build(),
                // changed username
                LogSourceUpdateRequest.builder().name("ssh").type(LogSourceType.SSH).enabled(false)
                        .config("{\"host\":\"93.184.216.34\",\"port\":\"22\",\"username\":\"root\",\"password\":\"••••••••\","
                                + "\"hostKeyFingerprint\":\"" + VALID_FP + "\",\"mode\":\"file\",\"logFilePath\":\"/var/log/app.log\"}")
                        .build(),
                // changed fingerprint
                LogSourceUpdateRequest.builder().name("ssh").type(LogSourceType.SSH).enabled(false)
                        .config("{\"host\":\"93.184.216.34\",\"port\":\"22\",\"username\":\"deploy\",\"password\":\"••••••••\","
                                + "\"hostKeyFingerprint\":\"" + OTHER_FP + "\",\"mode\":\"file\",\"logFilePath\":\"/var/log/app.log\"}")
                        .build(),
                // changed type
                LogSourceUpdateRequest.builder().name("ssh").type(LogSourceType.DOCKER).enabled(false)
                        .config("{\"host\":\"93.184.216.34\",\"port\":\"22\",\"username\":\"deploy\",\"password\":\"••••••••\"}")
                        .build()
        );

        for (LogSourceUpdateRequest req : retargeted) {
            assertThatThrownBy(() -> inProject(() -> service.update(7L, req)))
                    .isInstanceOf(CollectorException.class)
                    .hasFieldOrPropertyWithValue("errorCode", SourceConfigSecrets.CODE_CREDENTIALS_REQUIRED);
        }
        verify(repository, never()).save(any());
    }

    @Test
    void updateKeepsStoredPrivateKeyAndPassphraseWhenMasked() {
        LogSource existing = LogSource.builder()
                .id(7L).name("ssh").type(LogSourceType.SSH)
                .config("{\"host\":\"93.184.216.34\",\"username\":\"deploy\",\"privateKey\":\"" + SAMPLE_PEM + "\","
                        + "\"passphrase\":\"pass123\",\"hostKeyFingerprint\":\"" + VALID_FP + "\","
                        + "\"mode\":\"docker\",\"containerId\":\"f5d04ee310af\"}")
                .enabled(false).build();
        when(repository.findByIdAndProjectId(7L, 6L)).thenReturn(Optional.of(existing));
        when(repository.save(any(LogSource.class))).thenAnswer(inv -> inv.getArgument(0));
        doCallRealMethod().when(mapper).updateEntity(any(LogSource.class), any(LogSourceUpdateRequest.class));

        inProject(() -> service.update(7L, LogSourceUpdateRequest.builder()
                .name("ssh").type(LogSourceType.SSH).enabled(false)
                .config("{\"host\":\"93.184.216.34\",\"username\":\"deploy\",\"privateKey\":\"••••••••\","
                        + "\"passphrase\":\"••••••••\",\"hostKeyFingerprint\":\"" + VALID_FP + "\","
                        + "\"mode\":\"docker\",\"containerId\":\"web-api\"}")
                .build()));

        assertThat(existing.getConfig())
                .contains("BEGIN OPENSSH PRIVATE KEY")
                .contains("\"passphrase\":\"pass123\"")
                .contains("\"containerId\":\"web-api\"");
    }

    @Test
    void updateStoresNewSecretWhenClientSendsOne() {
        LogSource existing = LogSource.builder()
                .id(7L).name("ssh").type(LogSourceType.SSH)
                .config("{\"host\":\"93.184.216.34\",\"username\":\"deploy\",\"password\":\"old\","
                        + "\"hostKeyFingerprint\":\"" + VALID_FP + "\",\"logFilePath\":\"/var/log/app.log\"}")
                .enabled(false).build();
        when(repository.findByIdAndProjectId(7L, 6L)).thenReturn(Optional.of(existing));
        when(repository.save(any(LogSource.class))).thenAnswer(inv -> inv.getArgument(0));
        doCallRealMethod().when(mapper).updateEntity(any(LogSource.class), any(LogSourceUpdateRequest.class));

        inProject(() -> service.update(7L, LogSourceUpdateRequest.builder()
                .name("ssh").type(LogSourceType.SSH).enabled(false)
                .config("{\"host\":\"93.184.216.34\",\"username\":\"deploy\",\"password\":\"new-secret\","
                        + "\"hostKeyFingerprint\":\"" + VALID_FP + "\",\"logFilePath\":\"/var/log/app.log\"}")
                .build()));

        assertThat(existing.getConfig()).contains("new-secret").doesNotContain("old");
    }

    @Test
    void createRejectsDisallowedPrivateSshTarget() {
        when(sshTargetPolicy.resolveAndRequireAllowed("169.254.169.254", 4L))
                .thenThrow(new CollectorException("not allowed", SshTargetPolicy.CODE_TARGET_NOT_ALLOWED));
        LogSource source = LogSource.builder()
                .name("ssh").type(LogSourceType.SSH)
                .config("{\"host\":\"169.254.169.254\",\"username\":\"deploy\",\"password\":\"pw\","
                        + "\"hostKeyFingerprint\":\"" + VALID_FP + "\",\"logFilePath\":\"/var/log/app.log\"}")
                .enabled(true).build();

        assertThatThrownBy(() -> inProject(() -> service.create(source)))
                .isInstanceOf(CollectorException.class)
                .hasFieldOrPropertyWithValue("errorCode", SshTargetPolicy.CODE_TARGET_NOT_ALLOWED);
        verify(repository, never()).save(any());
    }

    @Test
    void createRejectsSshSourceWithoutHostKeyFingerprint() {
        LogSource source = LogSource.builder()
                .name("ssh").type(LogSourceType.SSH)
                .config("{\"host\":\"93.184.216.34\",\"username\":\"deploy\",\"password\":\"pw\",\"logFilePath\":\"/var/log/app.log\"}")
                .enabled(true).build();

        assertThatThrownBy(() -> inProject(() -> service.create(source)))
                .isInstanceOf(CollectorException.class)
                .hasFieldOrPropertyWithValue("errorCode", SshSourceConfig.CODE_HOST_KEY_REQUIRED);
        verify(repository, never()).save(any());
    }

    @Test
    void createRejectsSshSourceWithPrivateKeyPath() {
        LogSource source = LogSource.builder()
                .name("ssh").type(LogSourceType.SSH)
                .config("{\"host\":\"93.184.216.34\",\"username\":\"deploy\",\"privateKeyPath\":\"/etc/shadow\","
                        + "\"hostKeyFingerprint\":\"" + VALID_FP + "\",\"logFilePath\":\"/var/log/app.log\"}")
                .enabled(true).build();

        assertThatThrownBy(() -> inProject(() -> service.create(source)))
                .isInstanceOf(CollectorException.class)
                .hasFieldOrPropertyWithValue("errorCode", SshSourceConfig.CODE_PRIVATE_KEY_PATH_NOT_ALLOWED);
        verify(repository, never()).save(any());
    }

    @Test
    void createRejectsSshSourceWithUnsafeLogFilePath() {
        LogSource source = LogSource.builder()
                .name("ssh").type(LogSourceType.SSH)
                .config("{\"host\":\"93.184.216.34\",\"username\":\"deploy\",\"password\":\"pw\","
                        + "\"hostKeyFingerprint\":\"" + VALID_FP + "\",\"logFilePath\":\"/var/log/app.log; rm -rf /\"}")
                .enabled(true).build();

        assertThatThrownBy(() -> inProject(() -> service.create(source)))
                .isInstanceOf(CollectorException.class)
                .hasFieldOrPropertyWithValue("errorCode", SshSourceConfig.CODE_INVALID_CONFIG);
        verify(repository, never()).save(any());
    }

    @Test
    void createRejectsSshSourceWithInvalidDockerContainerId() {
        LogSource source = LogSource.builder()
                .name("ssh").type(LogSourceType.SSH)
                .config("{\"host\":\"93.184.216.34\",\"username\":\"deploy\",\"password\":\"pw\","
                        + "\"hostKeyFingerprint\":\"" + VALID_FP + "\",\"mode\":\"docker\",\"containerId\":\"-bad;id\"}")
                .enabled(true).build();

        assertThatThrownBy(() -> inProject(() -> service.create(source)))
                .isInstanceOf(CollectorException.class)
                .hasFieldOrPropertyWithValue("errorCode", SshSourceConfig.CODE_INVALID_CONFIG);
        verify(repository, never()).save(any());
    }

    @Test
    void testConfigAllowsMissingHostKeyFingerprintForProbingButStillRejectsInjection() {
        LogSourceCreateRequest validProbe = LogSourceCreateRequest.builder()
                .name("ssh").type(LogSourceType.SSH)
                .config("{\"host\":\"93.184.216.34\",\"username\":\"deploy\",\"password\":\"pw\",\"logFilePath\":\"/var/log/app.log\"}")
                .build();
        ConnectionTestResult probeResult = ConnectionTestResult.failed(
                "HOST_KEY_UNVERIFIED", "unverified", VALID_FP, "ssh-ed25519");
        when(orchestrator.testSourceDetailed(any(LogSource.class))).thenReturn(probeResult);

        ConnectionTestResult result = inProject(() -> service.testConnectionDetailed(validProbe));
        assertThat(result).isEqualTo(probeResult);

        LogSourceCreateRequest injected = LogSourceCreateRequest.builder()
                .name("ssh").type(LogSourceType.SSH)
                .config("{\"host\":\"93.184.216.34\",\"username\":\"deploy\",\"password\":\"pw\",\"logFilePath\":\"/var/log/$(id)\"}")
                .build();
        assertThatThrownBy(() -> inProject(() -> service.testConnectionDetailed(injected)))
                .isInstanceOf(CollectorException.class)
                .hasFieldOrPropertyWithValue("errorCode", SshSourceConfig.CODE_INVALID_CONFIG);
    }

    @Test
    void testConnectionWithOverrideRestoresMaskedSecretsOnlyWhenTargetUnchangedAndRunsOutsideTx() {
        LogSource existing = LogSource.builder()
                .id(7L).name("ssh").type(LogSourceType.SSH)
                .config("{\"host\":\"93.184.216.34\",\"port\":\"22\",\"username\":\"deploy\","
                        + "\"privateKey\":\"" + SAMPLE_PEM + "\","
                        + "\"hostKeyFingerprint\":\"" + VALID_FP + "\",\"logFilePath\":\"/var/log/app.log\"}")
                .enabled(true).build();
        when(repository.findByIdAndProjectId(7L, 6L)).thenReturn(Optional.of(existing));
        AtomicBoolean testCalledInTx = new AtomicBoolean(true);
        when(orchestrator.testSourceDetailed(any(LogSource.class))).thenAnswer(inv -> {
            testCalledInTx.set(TransactionSynchronizationManager.isActualTransactionActive());
            return ConnectionTestResult.connected(VALID_FP, "ssh-ed25519");
        });

        LogSourceUpdateRequest override = LogSourceUpdateRequest.builder()
                .name("ssh").type(LogSourceType.SSH).enabled(true)
                .config("{\"host\":\"93.184.216.34\",\"port\":\"22\",\"username\":\"deploy\",\"privateKey\":\"••••••••\","
                        + "\"hostKeyFingerprint\":\"" + VALID_FP + "\",\"logFilePath\":\"/var/log/other.log\"}")
                .build();

        ConnectionTestResult result = inProject(() -> service.testConnectionDetailed(7L, override));

        assertThat(result.connected()).isTrue();
        assertThat(testCalledInTx.get()).isFalse();
        verify(orchestrator).testSourceDetailed(argThat(src ->
                src.getConfig().contains("BEGIN OPENSSH PRIVATE KEY")
                        && src.getConfig().contains(VALID_FP)));
    }

    @Test
    void testConnectionWithOverrideRejectsTypeMismatchAndRetargetingWithMaskedSecrets() {
        when(permissions.allowed(4L)).thenReturn(true);
        LogSource existing = LogSource.builder()
                .id(7L).workspaceId(4L).projectId(6L).name("ssh").type(LogSourceType.SSH)
                .config("{\"host\":\"93.184.216.34\",\"port\":\"22\",\"username\":\"deploy\","
                        + "\"password\":\"s3cret\",\"hostKeyFingerprint\":\"" + VALID_FP + "\","
                        + "\"logFilePath\":\"/var/log/app.log\"}")
                .enabled(true).build();
        when(repository.findByIdAndProjectId(7L, 6L)).thenReturn(Optional.of(existing));

        // Retargeting host with mask -> SSH_CREDENTIALS_REQUIRED
        LogSourceUpdateRequest retargetedHost = LogSourceUpdateRequest.builder()
                .name("ssh").type(LogSourceType.SSH).enabled(true)
                .config("{\"host\":\"attacker.example\",\"port\":\"22\",\"username\":\"deploy\","
                        + "\"password\":\"••••••••\",\"hostKeyFingerprint\":\"" + OTHER_FP + "\","
                        + "\"logFilePath\":\"/var/log/app.log\"}")
                .build();
        assertThatThrownBy(() -> inProject(() -> service.testConnectionDetailed(7L, retargetedHost)))
                .isInstanceOf(CollectorException.class)
                .hasFieldOrPropertyWithValue("errorCode", SourceConfigSecrets.CODE_CREDENTIALS_REQUIRED);

        // Changing type without mask on test override -> SOURCE_TYPE_MISMATCH
        LogSourceUpdateRequest differentType = LogSourceUpdateRequest.builder()
                .name("ssh").type(LogSourceType.DOCKER).enabled(true)
                .config("{\"dockerHost\":\"tcp://docker-proxy:2375\",\"containerId\":\"app\"}")
                .build();
        assertThatThrownBy(() -> inProject(() -> service.testConnectionDetailed(7L, differentType)))
                .isInstanceOf(CollectorException.class)
                .hasFieldOrPropertyWithValue("errorCode", LogSourceService.CODE_SOURCE_TYPE_MISMATCH);

        verifyNoInteractions(orchestrator);
    }

    @Test
    void createRejectsLocalFileOutsideAllowedDirectories() {
        when(permissions.allowed(4L)).thenReturn(true);
        when(pathPolicy.requireAllowed("/etc/passwd"))
                .thenThrow(new CollectorException("outside", "LOCAL_FILE_PATH_NOT_ALLOWED"));
        LogSource source = LogSource.builder()
                .name("passwd").type(LogSourceType.LOCAL_FILE)
                .config("{\"logFilePath\":\"/etc/passwd\"}").enabled(true).build();

        assertThatThrownBy(() -> inProject(() -> service.create(source)))
                .isInstanceOf(CollectorException.class)
                .hasFieldOrPropertyWithValue("errorCode", "LOCAL_FILE_PATH_NOT_ALLOWED");
        verify(repository, never()).save(any());
        verify(orchestrator, never()).startSource(any());
    }

    @Test
    void createDoesNotCheckPathPolicyForOtherSourceTypes() {
        when(permissions.allowed(4L)).thenReturn(true);
        LogSource source = LogSource.builder()
                .name("docker").type(LogSourceType.DOCKER).config("{}").enabled(false).build();
        when(repository.save(source)).thenReturn(source);

        TenantContext.runAs(4L, 6L, () -> service.create(source));

        verifyNoInteractions(pathPolicy);
    }

    // ── P11 / 21: types that read the server's own resources ──

    /** The configs are invalid or forbidden on purpose: the answer must be about the type. */
    @ParameterizedTest
    @EnumSource(value = LogSourceType.class, names = {"DOCKER", "LOCAL_FILE", "KUBERNETES"})
    void aWorkspaceWithoutPermissionCannotUseHostSourceTypesOnAnyPath(LogSourceType type) {
        String config = "{\"logFilePath\":\"/etc/passwd\",\"password\":\"" + SourceConfigSecrets.MASK + "\"}";
        LogSource stored = LogSource.builder().id(7L).workspaceId(4L).projectId(6L).name("old").type(type)
                .config("{}").enabled(false).build();
        LogSource http = LogSource.builder().id(8L).workspaceId(4L).projectId(6L).name("http").type(LogSourceType.HTTP)
                .config("{}").enabled(false).build();
        when(repository.findByIdAndProjectId(7L, 6L)).thenReturn(Optional.of(stored));
        when(repository.findByIdAndProjectId(8L, 6L)).thenReturn(Optional.of(http));
        LogSourceUpdateRequest request = LogSourceUpdateRequest.builder().name("x").type(type).config(config).build();
        LogSourceUpdateRequest otherType = LogSourceUpdateRequest.builder().name("x").type(LogSourceType.SSH)
                .config("{}").build();

        assertTypeRefused(() -> service.create(LogSource.builder().name("x").type(type).config(config).build()));
        assertTypeRefused(() -> service.update(7L, request));
        assertTypeRefused(() -> service.update(8L, request));
        assertTypeRefused(() -> service.update(8L, LogSource.builder().name("x").type(type).config(config).build()));
        assertTypeRefused(() -> service.enable(7L));
        assertTypeRefused(() -> service.testConnectionDetailed(
                LogSourceCreateRequest.builder().name("x").type(type).config(config).build()));
        assertTypeRefused(() -> service.testConnectionDetailed(7L));
        assertTypeRefused(() -> service.testConnectionDetailed(7L, request));
        assertTypeRefused(() -> service.testConnectionDetailed(7L, otherType));
        assertTypeRefused(() -> service.testConnectionDetailed(8L, request));

        verify(repository, never()).save(any());
        verifyNoInteractions(orchestrator, pathPolicy, sshTargetPolicy);
        assertThat(stored.isEnabled()).isFalse();
    }

    @Test
    void aSourceWithoutAWorkspaceHasNoPermission() {
        LogSource stored = LogSource.builder().id(7L).name("old").type(LogSourceType.LOCAL_FILE).config("{}").build();
        when(repository.findByIdAndProjectId(7L, 6L)).thenReturn(Optional.of(stored));
        when(permissions.allowed(4L)).thenReturn(true);

        assertTypeRefused(() -> service.enable(7L));
        verify(permissions).allowed(null);
    }

    @Test
    void aForbiddenSourceCanStillBeListedDisabledAndDeleted() {
        LogSource stored = LogSource.builder().id(7L).workspaceId(4L).projectId(6L).name("old")
                .type(LogSourceType.DOCKER).config("{}").enabled(true).build();
        when(repository.findByIdAndProjectId(7L, 6L)).thenReturn(Optional.of(stored));
        when(repository.findByProjectId(6L)).thenReturn(List.of(stored));
        when(repository.save(any(LogSource.class))).thenAnswer(inv -> inv.getArgument(0));

        assertThat(inProject(() -> service.findAll())).containsExactly(stored);
        assertThat(inProject(() -> service.disable(7L)).isEnabled()).isFalse();
        inProject(() -> {
            service.delete(7L);
            return null;
        });

        verify(repository).deleteByIdAndProjectId(7L, 6L);
    }

    /** The way out of a forbidden type; only what the source becomes counts. */
    @Test
    void aForbiddenSourceCanBecomeAnAllowedType() {
        doCallRealMethod().when(mapper).updateEntity(any(LogSource.class), any(LogSourceUpdateRequest.class));
        LogSource stored = LogSource.builder().id(7L).workspaceId(4L).projectId(6L).name("old")
                .type(LogSourceType.DOCKER).config("{}").enabled(false).build();
        when(repository.findByIdAndProjectId(7L, 6L)).thenReturn(Optional.of(stored));
        when(repository.save(any(LogSource.class))).thenAnswer(inv -> inv.getArgument(0));

        LogSource updated = inProject(() -> service.update(7L,
                LogSource.builder().name("http").type(LogSourceType.HTTP).config("{}").enabled(false).build()));

        assertThat(updated.getType()).isEqualTo(LogSourceType.HTTP);
    }

    @Test
    void enableChecksTheSshTargetAgainInTheWorkspaceOfTheSource() {
        LogSource stored = sshSource("10.0.0.5");
        when(repository.findByIdAndProjectId(7L, 6L)).thenReturn(Optional.of(stored));
        when(sshTargetPolicy.resolveAndRequireAllowed("10.0.0.5", 4L))
                .thenThrow(new CollectorException("not allowed", SshTargetPolicy.CODE_TARGET_NOT_ALLOWED));

        assertThatThrownBy(() -> inProject(() -> service.enable(7L)))
                .isInstanceOf(CollectorException.class)
                .hasFieldOrPropertyWithValue("errorCode", SshTargetPolicy.CODE_TARGET_NOT_ALLOWED);

        assertThat(stored.isEnabled()).isFalse();
        verify(repository, never()).save(any());
        verifyNoInteractions(orchestrator);
    }

    /** The adapter asks for the permission of the source's workspace, so a test must name it. */
    @Test
    void connectionTestsCarryTheWorkspaceAndProject() {
        LogSource stored = sshSource("93.184.216.34");
        when(repository.findByIdAndProjectId(7L, 6L)).thenReturn(Optional.of(stored));
        when(orchestrator.testSourceDetailed(any(LogSource.class))).thenReturn(ConnectionTestResult.of(false));

        inProject(() -> service.testConnectionDetailed(LogSourceCreateRequest.builder()
                .name("new").type(LogSourceType.SSH).config(stored.getConfig()).build()));
        inProject(() -> service.testConnectionDetailed(7L, LogSourceUpdateRequest.builder()
                .name("edited").type(LogSourceType.SSH).config(stored.getConfig()).build()));

        for (String name : List.of("new", "edited")) {
            verify(orchestrator).testSourceDetailed(argThat(tested -> tested.getName().equals(name)
                    && tested.getWorkspaceId() == 4L && tested.getProjectId() == 6L));
        }
    }

    // ── A slow name server must not hold a database connection ──

    @Test
    void theSshTargetIsResolvedOutsideAnyTransactionAndTheRowIsWrittenInsideOne() {
        doCallRealMethod().when(mapper).updateEntity(any(LogSource.class), any(LogSourceUpdateRequest.class));
        LogSource stored = sshSource("93.184.216.34");
        when(repository.findByIdAndProjectId(7L, 6L)).thenReturn(Optional.of(stored));
        List<Boolean> resolvedInTransaction = new ArrayList<>();
        List<Boolean> savedInTransaction = new ArrayList<>();
        when(sshTargetPolicy.resolveAndRequireAllowed(any(), any())).thenAnswer(inv -> {
            resolvedInTransaction.add(TransactionSynchronizationManager.isActualTransactionActive()
                    || TransactionSynchronizationManager.isSynchronizationActive());
            return null;
        });
        when(repository.save(any(LogSource.class))).thenAnswer(inv -> {
            savedInTransaction.add(TransactionSynchronizationManager.isActualTransactionActive());
            return inv.getArgument(0);
        });

        inProject(() -> service.create(sshSource("93.184.216.34")));
        inProject(() -> service.update(7L, sshUpdate("93.184.216.34", "pw")));
        inProject(() -> service.enable(7L));

        assertThat(resolvedInTransaction).containsExactly(false, false, false);
        assertThat(savedInTransaction).containsExactly(true, true, true);
    }

    /** It would stay open while the name server is asked, whatever this class does. */
    @Test
    void aTransactionOfTheCallerIsRefused() {
        when(repository.findByIdAndProjectId(7L, 6L)).thenReturn(Optional.of(sshSource("93.184.216.34")));
        TransactionTemplate outer = new TransactionTemplate(new NoDatabaseTransactionManager());

        for (Supplier<?> work : List.<Supplier<?>>of(
                () -> service.create(sshSource("93.184.216.34")),
                () -> service.update(7L, sshUpdate("93.184.216.34", "pw")),
                () -> service.enable(7L),
                () -> service.testConnectionDetailed(7L))) {
            assertThatThrownBy(() -> inProject(() -> outer.execute(status -> work.get())))
                    .isInstanceOf(IllegalStateException.class);
        }
        verifyNoInteractions(sshTargetPolicy, orchestrator);
        verify(repository, never()).save(any());
    }

    /** The masked password stands for another one by now, so the result was never validated. */
    @Test
    void anUpdateIsRefusedWhenTheRowItWasMergedWithHasChanged() {
        LogSource read = sshSource("93.184.216.34");
        LogSource changed = sshSource("93.184.216.34");
        changed.setConfig(changed.getConfig().replace("\"pw\"", "\"rotated\""));
        when(repository.findByIdAndProjectId(7L, 6L)).thenReturn(Optional.of(read), Optional.of(changed));

        assertThatThrownBy(() -> inProject(() ->
                service.update(7L, sshUpdate("93.184.216.34", SourceConfigSecrets.MASK))))
                .isInstanceOf(ConflictException.class)
                .hasFieldOrPropertyWithValue("errorCode", "SOURCE_CHANGED");

        verify(repository, never()).save(any());
        verifyNoInteractions(orchestrator);
    }

    @Test
    void enableIsRefusedWhenTheTargetChangedAfterItWasValidated() {
        LogSource changed = sshSource("10.0.0.5");
        when(repository.findByIdAndProjectId(7L, 6L))
                .thenReturn(Optional.of(sshSource("93.184.216.34")), Optional.of(changed));

        assertThatThrownBy(() -> inProject(() -> service.enable(7L)))
                .isInstanceOf(ConflictException.class)
                .hasFieldOrPropertyWithValue("errorCode", "SOURCE_CHANGED");

        assertThat(changed.isEnabled()).isFalse();
        verify(repository, never()).save(any());
        verifyNoInteractions(orchestrator);
    }

    @Test
    void aPermissionTakenAwayDuringTheValidationCountsWhenTheRowIsWritten() {
        LogSource stored = LogSource.builder().id(7L).workspaceId(4L).projectId(6L).name("files")
                .type(LogSourceType.LOCAL_FILE).config("{\"logFilePath\":\"/var/log/a.log\"}").enabled(false).build();
        when(repository.findByIdAndProjectId(7L, 6L)).thenReturn(Optional.of(stored));
        LogSourceUpdateRequest request = LogSourceUpdateRequest.builder().name("files").type(LogSourceType.LOCAL_FILE)
                .config(stored.getConfig()).build();

        for (Supplier<?> work : List.<Supplier<?>>of(
                () -> service.create(LogSource.builder().name("files").type(LogSourceType.LOCAL_FILE)
                        .config(stored.getConfig()).build()),
                () -> service.update(7L, request),
                () -> service.enable(7L))) {
            reset(permissions);
            when(permissions.allowed(4L)).thenReturn(true, false);
            assertTypeRefused(work);
        }
        verify(repository, never()).save(any());
        verifyNoInteractions(orchestrator);
    }

    @Test
    void unreadableSecretsBlockEnableTestAndMaskedUpdateButAllowReplacingCredentialsAndDisable() {
        doCallRealMethod().when(mapper).updateEntity(any(LogSource.class), any(LogSourceUpdateRequest.class));
        LogSource broken = sshSource("93.184.216.34");
        broken.setSecretUnreadable(true);
        when(repository.findByIdAndProjectId(7L, 6L)).thenReturn(Optional.of(broken));
        when(repository.save(any(LogSource.class))).thenAnswer(inv -> inv.getArgument(0));

        assertThatThrownBy(() -> inProject(() -> service.enable(7L)))
                .isInstanceOf(CollectorException.class)
                .hasFieldOrPropertyWithValue("errorCode", SourceConfigSecrets.CODE_SECRET_UNREADABLE);
        assertThatThrownBy(() -> inProject(() -> service.testConnectionDetailed(7L)))
                .isInstanceOf(CollectorException.class)
                .hasFieldOrPropertyWithValue("errorCode", SourceConfigSecrets.CODE_SECRET_UNREADABLE);
        assertThatThrownBy(() -> inProject(() ->
                service.update(7L, sshUpdate("93.184.216.34", SourceConfigSecrets.MASK))))
                .isInstanceOf(CollectorException.class)
                .hasFieldOrPropertyWithValue("errorCode", SourceConfigSecrets.CODE_SECRET_UNREADABLE);

        // Disabling keeps working without failing on decryption.
        LogSource disabled = inProject(() -> service.disable(7L));
        assertThat(disabled.isEnabled()).isFalse();

        // Re-entering a fresh password clears the unreadable flag and saves cleanly.
        LogSource fixed = inProject(() -> service.update(7L, sshUpdate("93.184.216.34", "fresh-secret")));
        assertThat(fixed.isSecretUnreadable()).isFalse();
        assertThat(fixed.getConfig()).contains("fresh-secret");
    }

    @Test
    void createAndUpdateRejectNonTextSecretScalarsInObjectsOrArrays() {
        LogSource existing = LogSource.builder()
                .id(7L).workspaceId(4L).projectId(6L).name("http").type(LogSourceType.HTTP)
                .config("{\"apiKey\":\"ok\"}").enabled(false).build();
        when(repository.findByIdAndProjectId(7L, 6L)).thenReturn(Optional.of(existing));

        for (String badConfig : List.of(
                "{\"apiKey\":12345}",
                "{\"secret\":true}",
                "{\"auth\":{\"token\":99}}",
                "{\"hosts\":[{\"host\":\"a\",\"password\":42}]}",
                "{\"tokens\":[false]}")) {
            assertThatThrownBy(() -> inProject(() -> service.create(LogSource.builder()
                    .name("http").type(LogSourceType.HTTP).config(badConfig).enabled(false).build())))
                    .as("create %s", badConfig)
                    .isInstanceOf(CollectorException.class)
                    .hasFieldOrPropertyWithValue("errorCode", SourceConfigSecrets.CODE_INVALID_SOURCE_CONFIG);

            assertThatThrownBy(() -> inProject(() -> service.update(7L, LogSourceUpdateRequest.builder()
                    .name("http").type(LogSourceType.HTTP).config(badConfig).enabled(false).build())))
                    .as("update %s", badConfig)
                    .isInstanceOf(CollectorException.class)
                    .hasFieldOrPropertyWithValue("errorCode", SourceConfigSecrets.CODE_INVALID_SOURCE_CONFIG);
        }
        verify(repository, never()).save(any());
    }

    @Test
    void updateRejectsMaskedSecretInsideArrayOrNestedObject() {
        LogSource existing = LogSource.builder()
                .id(7L).workspaceId(4L).projectId(6L).name("http").type(LogSourceType.HTTP)
                .config("{\"hosts\":[{\"host\":\"a\",\"password\":\"pa\"}],\"auth\":{\"token\":\"t1\"}}")
                .enabled(false).build();
        when(repository.findByIdAndProjectId(7L, 6L)).thenReturn(Optional.of(existing));

        for (String nestedMask : List.of(
                "{\"hosts\":[{\"host\":\"evil\",\"password\":\"" + SourceConfigSecrets.MASK + "\"}]}",
                "{\"auth\":{\"token\":\"" + SourceConfigSecrets.MASK + "\"}}")) {
            assertThatThrownBy(() -> inProject(() -> service.update(7L, LogSourceUpdateRequest.builder()
                    .name("http").type(LogSourceType.HTTP).config(nestedMask).enabled(false).build())))
                    .as("nested mask %s", nestedMask)
                    .isInstanceOf(CollectorException.class)
                    .hasFieldOrPropertyWithValue("errorCode", SourceConfigSecrets.CODE_CREDENTIALS_REQUIRED)
                    .hasMessageContaining("re-enter");
        }
        verify(repository, never()).save(any());
    }

    private static LogSourceUpdateRequest sshUpdate(String host, String password) {
        return LogSourceUpdateRequest.builder().name("ssh").type(LogSourceType.SSH)
                .config(sshSource(host).getConfig().replace("\"pw\"", "\"" + password + "\"")).enabled(false).build();
    }

    /** Real transaction bookkeeping of Spring, with nothing behind it. */
    private static final class NoDatabaseTransactionManager extends AbstractPlatformTransactionManager {
        private static final ThreadLocal<Boolean> OPEN = ThreadLocal.withInitial(() -> false);

        @Override
        protected Object doGetTransaction() {
            return this;
        }

        @Override
        protected boolean isExistingTransaction(Object transaction) {
            return OPEN.get();
        }

        @Override
        protected void doBegin(Object transaction, TransactionDefinition definition) {
            OPEN.set(true);
        }

        @Override
        protected void doCommit(DefaultTransactionStatus status) {
            // nothing to write
        }

        @Override
        protected void doRollback(DefaultTransactionStatus status) {
            // nothing to undo
        }

        @Override
        protected void doSetRollbackOnly(DefaultTransactionStatus status) {
            // the outer transaction of the test is rolled back by the exception itself
        }

        @Override
        protected void doCleanupAfterCompletion(Object transaction) {
            OPEN.remove();
        }
    }

    private static LogSource sshSource(String host) {
        return LogSource.builder().id(7L).workspaceId(4L).projectId(6L).name("ssh").type(LogSourceType.SSH)
                .config("{\"host\":\"" + host + "\",\"username\":\"deploy\",\"password\":\"pw\","
                        + "\"hostKeyFingerprint\":\"" + VALID_FP + "\",\"logFilePath\":\"/var/log/app.log\"}")
                .enabled(false).build();
    }

    private static void assertTypeRefused(Supplier<?> work) {
        assertThatThrownBy(() -> inProject(work))
                .isInstanceOf(ForbiddenException.class)
                .hasFieldOrPropertyWithValue("errorCode", "SOURCE_TYPE_NOT_ALLOWED");
    }

    /** As a request of project 6 runs it. */
    private static <T> T inProject(Supplier<T> work) {
        return TenantContext.runAs(4L, 6L, work);
    }
}
