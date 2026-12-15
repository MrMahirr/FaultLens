package com.faultlens.collector.service;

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
import com.faultlens.common.tenant.ProjectLiveness;
import com.faultlens.common.tenant.TenantContext;
import com.faultlens.common.tenant.TenantScope;
import java.util.List;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionOperations;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@Service
public class LogSourceService {
    private final ProjectLiveness projects;
    public static final String CODE_SOURCE_TYPE_MISMATCH = "SOURCE_TYPE_MISMATCH";

    private final LogSourceRepository repository;
    private final CollectorOrchestrator orchestrator;
    private final LogSourceMapper mapper;
    private final LocalFilePathPolicy localFilePathPolicy;
    private final SshTargetPolicy sshTargetPolicy;
    private final TransactionOperations readOnlyTransaction;

    private static final ObjectMapper JSON = new ObjectMapper();

    @Autowired
    public LogSourceService(
            LogSourceRepository repository,
            CollectorOrchestrator orchestrator,
            LogSourceMapper mapper,
            LocalFilePathPolicy localFilePathPolicy,
            SshTargetPolicy sshTargetPolicy,
            PlatformTransactionManager transactionManager,
            ProjectLiveness projects) {
        this(repository, orchestrator, mapper, localFilePathPolicy, sshTargetPolicy,
                readOnlyTemplate(transactionManager), projects);
    }

    LogSourceService(
            LogSourceRepository repository,
            CollectorOrchestrator orchestrator,
            LogSourceMapper mapper,
            LocalFilePathPolicy localFilePathPolicy,
            SshTargetPolicy sshTargetPolicy,
            TransactionOperations readOnlyTransaction,
            ProjectLiveness projects) {
        this.projects = projects;
        this.repository = repository;
        this.orchestrator = orchestrator;
        this.mapper = mapper;
        this.localFilePathPolicy = localFilePathPolicy;
        this.sshTargetPolicy = sshTargetPolicy;
        this.readOnlyTransaction = readOnlyTransaction;
    }

    private static TransactionTemplate readOnlyTemplate(PlatformTransactionManager transactionManager) {
        TransactionTemplate template = new TransactionTemplate(transactionManager);
        template.setReadOnly(true);
        return template;
    }

    /**
     * Creates a log source from a request and starts streaming when enabled.
     */
    @Transactional
    public LogSource create(LogSourceCreateRequest request) {
        return create(mapper.toEntity(request));
    }

    /**
     * Creates a log source in the current project and starts streaming when enabled.
     */
    @Transactional
    public LogSource create(LogSource source) {
        validate(source);
        TenantScope tenant = TenantContext.requireProjectScope();
        projects.requireLive(tenant.projectId());
        source.setWorkspaceId(tenant.workspaceId());
        source.setProjectId(tenant.projectId());
        LogSource saved = repository.save(source);
        if (saved.isEnabled()) {
            orchestrator.startSource(saved);
        }
        return saved;
    }

    /**
     * Updates a log source from a request and restarts streaming when needed.
     */
    @Transactional
    public LogSource update(Long id, LogSourceUpdateRequest request) {
        LogSource existing = get(id);
        projects.requireLive(TenantContext.requireProjectId());
        // Clients receive secrets masked; restoring is only allowed when target identity is unchanged.
        request.setConfig(SourceConfigSecrets.restoreMasked(
                request.getType(), request.getConfig(), existing.getType(), existing.getConfig()));
        mapper.updateEntity(existing, request);
        return saveAndRestart(existing);
    }

    /**
     * Updates a log source and restarts streaming when needed.
     */
    @Transactional
    public LogSource update(Long id, LogSource source) {
        LogSource existing = get(id);
        projects.requireLive(TenantContext.requireProjectId());
        String restoredConfig = SourceConfigSecrets.restoreMasked(
                source.getType(), source.getConfig(), existing.getType(), existing.getConfig());
        existing.setName(source.getName());
        existing.setType(source.getType());
        existing.setConfig(restoredConfig);
        existing.setEnabled(source.isEnabled());
        return saveAndRestart(existing);
    }

    /**
     * Deletes a log source and stops its stream. The source is looked up first: an id of another
     * project must not stop the collection there.
     */
    @Transactional
    public void delete(Long id) {
        orchestrator.stopSource(get(id));
        repository.deleteByIdAndProjectId(id, TenantContext.requireProjectId());
    }

    /**
     * Returns the sources of the current project.
     */
    @Transactional(readOnly = true)
    public List<LogSource> list() {
        return repository.findByProjectId(TenantContext.requireProjectId());
    }

    /**
     * Returns the sources of the current project.
     */
    @Transactional(readOnly = true)
    public List<LogSource> findAll() {
        return list();
    }

    /**
     * Returns a source of the current project; one of another project is as unknown as a missing one.
     */
    @Transactional(readOnly = true)
    public LogSource get(Long id) {
        return repository.findByIdAndProjectId(id, TenantContext.requireProjectId())
                .orElseThrow(() -> new ResourceNotFoundException("Log source not found: " + id));
    }

    /**
     * Returns a source by id.
     */
    @Transactional(readOnly = true)
    public LogSource findById(Long id) {
        return get(id);
    }

    /**
     * Enables a source and starts streaming.
     */
    @Transactional
    public LogSource enable(Long id) {
        LogSource source = get(id);
        projects.requireLive(TenantContext.requireProjectId());
        source.setEnabled(true);
        LogSource saved = repository.save(source);
        orchestrator.startSource(saved);
        return saved;
    }

    /**
     * Disables a source and stops streaming.
     */
    @Transactional
    public LogSource disable(Long id) {
        LogSource source = get(id);
        source.setEnabled(false);
        orchestrator.stopSource(source);
        return repository.save(source);
    }

    /**
     * Tests source connectivity for an existing source without holding a DB connection during I/O.
     */
    public boolean testConnection(Long id) {
        return testConnectionDetailed(id).connected();
    }

    /**
     * Tests source connectivity for an existing source and returns detailed diagnostics.
     * Loads the source inside a short read-only transaction and executes network I/O outside it.
     */
    public ConnectionTestResult testConnectionDetailed(Long id) {
        LogSource source = loadForTest(id);
        validateForTest(source);
        ConnectionTestResult result = testDetailed(source);
        if (result.connected()) {
            orchestrator.resumeIfHalted(source);
        }
        return result;
    }

    /**
     * Tests an edited configuration against an existing source without saving it. Loads the source
     * in a short read-only transaction and executes network I/O outside it. Masked secret placeholders
     * are restored only when the type and target identity match the stored source.
     */
    public ConnectionTestResult testConnectionDetailed(Long id, LogSourceUpdateRequest override) {
        LogSource existing = loadForTest(id);
        String mergedConfig = SourceConfigSecrets.restoreMasked(
                override.getType(), override.getConfig(), existing.getType(), existing.getConfig());
        if (override.getType() != existing.getType()) {
            throw new CollectorException(
                    "Override source type must match existing source type", CODE_SOURCE_TYPE_MISMATCH);
        }
        LogSource candidate = LogSource.builder()
                .id(existing.getId())
                .name(override.getName())
                .type(override.getType())
                .config(mergedConfig)
                .enabled(override.isEnabled())
                .build();
        validateForTest(candidate);
        return testDetailed(candidate);
    }

    /**
     * Tests source connectivity before saving.
     */
    public boolean testConnection(LogSourceCreateRequest request) {
        return testConnectionDetailed(request).connected();
    }

    /**
     * Tests source connectivity before saving and returns detailed diagnostics.
     */
    public ConnectionTestResult testConnectionDetailed(LogSourceCreateRequest request) {
        LogSource tempSource = new LogSource();
        tempSource.setName(request.getName());
        tempSource.setType(request.getType());
        tempSource.setConfig(request.getConfig());
        validateForTest(tempSource);
        return testDetailed(tempSource);
    }

    private LogSource loadForTest(Long id) {
        return readOnlyTransaction.execute(status -> get(id));
    }

    private ConnectionTestResult testDetailed(LogSource source) {
        ConnectionTestResult result = orchestrator.testSourceDetailed(source);
        return result != null ? result : ConnectionTestResult.of(orchestrator.testSource(source));
    }

    private LogSource saveAndRestart(LogSource source) {
        validate(source);
        LogSource saved = repository.save(source);
        orchestrator.stopSource(saved);
        if (saved.isEnabled()) {
            orchestrator.startSource(saved);
        }
        return saved;
    }

    /**
     * Validates source config before persisting:
     * - LOCAL_FILE paths must lie inside the configured allow-list (400 LOCAL_FILE_PATH_NOT_ALLOWED);
     * - SSH configs must have a confirmed hostKeyFingerprint, valid mode/path/containerId, no
     *   privateKeyPath, and an allowed target address (400 SSH_TARGET_NOT_ALLOWED).
     */
    private void validate(LogSource source) {
        if (source.getType() == LogSourceType.LOCAL_FILE) {
            localFilePathPolicy.requireAllowed(configValue(source.getConfig(), "logFilePath"));
        } else if (source.getType() == LogSourceType.SSH) {
            SshSourceConfig sshConfig = SshSourceConfig.parseForPersistence(source.getConfig());
            sshTargetPolicy.resolveAndRequireAllowed(sshConfig.host());
        }
    }

    private void validateForTest(LogSource source) {
        if (source.getType() == LogSourceType.SSH) {
            SshSourceConfig.parseForTest(source.getConfig());
        }
    }

    private static String configValue(String configJson, String key) {
        if (configJson == null || configJson.isBlank()) {
            return null;
        }
        try {
            JsonNode value = JSON.readTree(configJson).get(key);
            return value == null || value.isNull() ? null : value.asText();
        } catch (Exception ex) {
            throw new CollectorException("Invalid source config", "INVALID_SOURCE_CONFIG", ex);
        }
    }
}
