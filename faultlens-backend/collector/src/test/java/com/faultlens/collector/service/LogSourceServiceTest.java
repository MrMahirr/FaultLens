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
import com.faultlens.common.exception.ResourceNotFoundException;
import com.faultlens.common.tenant.TenantContext;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionOperations;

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
    private AtomicBoolean insideReadOnlyTx;

    @BeforeEach
    void setUp() {
        repository = mock(LogSourceRepository.class);
        orchestrator = mock(CollectorOrchestrator.class);
        mapper = mock(LogSourceMapper.class);
        pathPolicy = mock(LocalFilePathPolicy.class);
        sshTargetPolicy = mock(SshTargetPolicy.class);
        insideReadOnlyTx = new AtomicBoolean(false);
        TransactionOperations trackingTx = new TransactionOperations() {
            @Override
            public <T> T execute(TransactionCallback<T> action) {
                insideReadOnlyTx.set(true);
                try {
                    return action.doInTransaction(new SimpleTransactionStatus());
                } finally {
                    insideReadOnlyTx.set(false);
                }
            }
        };
        service = new LogSourceService(repository, orchestrator, mapper, pathPolicy, sshTargetPolicy, trackingTx, projectId -> { });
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
            repoCalledInTx.set(insideReadOnlyTx.get());
            return Optional.of(source);
        });
        when(orchestrator.testSource(source)).thenAnswer(inv -> {
            testCalledInTx.set(insideReadOnlyTx.get());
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
        LogSource existing = LogSource.builder()
                .id(7L).name("ssh").type(LogSourceType.SSH)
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
        when(sshTargetPolicy.resolveAndRequireAllowed("169.254.169.254"))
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

        ConnectionTestResult result = service.testConnectionDetailed(validProbe);
        assertThat(result).isEqualTo(probeResult);

        LogSourceCreateRequest injected = LogSourceCreateRequest.builder()
                .name("ssh").type(LogSourceType.SSH)
                .config("{\"host\":\"93.184.216.34\",\"username\":\"deploy\",\"password\":\"pw\",\"logFilePath\":\"/var/log/$(id)\"}")
                .build();
        assertThatThrownBy(() -> service.testConnectionDetailed(injected))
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
            testCalledInTx.set(insideReadOnlyTx.get());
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
        LogSource existing = LogSource.builder()
                .id(7L).name("ssh").type(LogSourceType.SSH)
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
