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
import com.faultlens.common.exception.ConflictException;
import com.faultlens.common.exception.ForbiddenException;
import com.faultlens.common.exception.ResourceNotFoundException;
import com.faultlens.common.tenant.HostSourcePermissions;
import com.faultlens.common.tenant.ProjectLiveness;
import com.faultlens.common.tenant.SourceQuota;
import com.faultlens.common.tenant.TenantContext;
import com.faultlens.common.tenant.TenantScope;
import java.util.List;
import java.util.Objects;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionOperations;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * The sources of the current project.
 *
 * <p>What is saved or enabled is validated first, and that can wait for a name server: a short read,
 * the validation without any transaction or database connection, then the write in a transaction of its
 * own, which repeats the checks that cost nothing and refuses a config other than the validated one.
 */
@Service
public class LogSourceService {
    private final ProjectLiveness projects;
    public static final String CODE_SOURCE_TYPE_MISMATCH = "SOURCE_TYPE_MISMATCH";
    public static final String CODE_SOURCE_CHANGED = "SOURCE_CHANGED";

    private final LogSourceRepository repository;
    private final CollectorOrchestrator orchestrator;
    private final LogSourceMapper mapper;
    private final LocalFilePathPolicy localFilePathPolicy;
    private final SshTargetPolicy sshTargetPolicy;
    private final HostSourcePermissions permissions;
    private final SourceQuota sourceQuota;
    private final TransactionOperations readOnlyTransaction;
    private final TransactionOperations writeTransaction;

    private static final ObjectMapper JSON = new ObjectMapper();

    public LogSourceService(
            LogSourceRepository repository,
            CollectorOrchestrator orchestrator,
            LogSourceMapper mapper,
            LocalFilePathPolicy localFilePathPolicy,
            SshTargetPolicy sshTargetPolicy,
            PlatformTransactionManager transactionManager,
            ProjectLiveness projects,
            HostSourcePermissions permissions,
            SourceQuota sourceQuota) {
        this.projects = projects;
        this.sourceQuota = sourceQuota;
        this.repository = repository;
        this.orchestrator = orchestrator;
        this.mapper = mapper;
        this.localFilePathPolicy = localFilePathPolicy;
        this.sshTargetPolicy = sshTargetPolicy;
        this.permissions = permissions;
        this.readOnlyTransaction = readOnlyTemplate(transactionManager);
        this.writeTransaction = new TransactionTemplate(transactionManager);
    }

    private static TransactionTemplate readOnlyTemplate(PlatformTransactionManager transactionManager) {
        TransactionTemplate template = new TransactionTemplate(transactionManager);
        template.setReadOnly(true);
        return template;
    }

    /**
     * Creates a log source from a request and starts streaming when enabled.
     */
    public LogSource create(LogSourceCreateRequest request) {
        return create(mapper.toEntity(request));
    }

    /**
     * Creates a log source in the current project and starts streaming when enabled.
     */
    public LogSource create(LogSource source) {
        requireNoTransaction();
        TenantScope tenant = TenantContext.requireProjectScope();
        source.setWorkspaceId(tenant.workspaceId());
        source.setProjectId(tenant.projectId());
        requireTypeAllowed(source.getType(), source.getWorkspaceId());
        validate(source);
        return writeTransaction.execute(status -> {
            requireTypeAllowed(source.getType(), source.getWorkspaceId());
            // Before requireLive: that takes a share lock on the workspace row, and the quota's FOR UPDATE
            // after it would let two parallel creates deadlock on the lock upgrade.
            sourceQuota.requireRoom(tenant.workspaceId());
            projects.requireLive(tenant.projectId());
            LogSource saved = repository.save(source);
            if (saved.isEnabled()) {
                orchestrator.startSource(saved);
            }
            return saved;
        });
    }

    /**
     * Updates a log source from a request and restarts streaming when needed.
     */
    public LogSource update(Long id, LogSourceUpdateRequest request) {
        LogSource stored = load(id);
        requireTypeAllowed(request.getType(), stored.getWorkspaceId());
        LogSource candidate = candidate(stored, request);
        validate(candidate);
        return writeTransaction.execute(status -> {
            LogSource existing = get(id);
            requireTypeAllowed(request.getType(), existing.getWorkspaceId());
            projects.requireLive(TenantContext.requireProjectId());
            // Restored again: the secrets in the row may be newer than those that were validated.
            request.setConfig(restoreMasked(existing, request));
            requireValidated(candidate, request.getType(), request.getConfig());
            mapper.updateEntity(existing, request);
            existing.setSecretUnreadable(false);
            LogSource saved = repository.save(existing);
            orchestrator.restartSource(saved);
            return saved;
        });
    }

    /**
     * Updates a log source and restarts streaming when needed.
     */
    public LogSource update(Long id, LogSource source) {
        return update(id, LogSourceUpdateRequest.builder().name(source.getName()).type(source.getType())
                .config(source.getConfig()).enabled(source.isEnabled()).build());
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
     * Enables a source and starts streaming. Checked like a new one: it may be older than the rules
     * that apply now.
     */
    public LogSource enable(Long id) {
        LogSource stored = load(id);
        requireTypeAllowed(stored.getType(), stored.getWorkspaceId());
        requireReadableSecrets(stored);
        validate(stored);
        return writeTransaction.execute(status -> {
            LogSource source = get(id);
            requireTypeAllowed(source.getType(), source.getWorkspaceId());
            projects.requireLive(TenantContext.requireProjectId());
            requireReadableSecrets(source);
            requireValidated(stored, source.getType(), source.getConfig());
            source.setEnabled(true);
            LogSource saved = repository.save(source);
            orchestrator.startSource(saved);
            return saved;
        });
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
        LogSource source = load(id);
        requireTypeAllowed(source.getType(), source.getWorkspaceId());
        requireReadableSecrets(source);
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
        LogSource existing = load(id);
        requireTypeAllowed(existing.getType(), existing.getWorkspaceId());
        requireTypeAllowed(override.getType(), existing.getWorkspaceId());
        LogSource candidate = candidate(existing, override);
        if (override.getType() != existing.getType()) {
            throw new CollectorException(
                    "Override source type must match existing source type", CODE_SOURCE_TYPE_MISMATCH);
        }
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
        TenantScope tenant = TenantContext.requireProjectScope();
        requireTypeAllowed(request.getType(), tenant.workspaceId());
        LogSource tempSource = new LogSource();
        tempSource.setWorkspaceId(tenant.workspaceId());
        tempSource.setProjectId(tenant.projectId());
        tempSource.setName(request.getName());
        tempSource.setType(request.getType());
        tempSource.setConfig(request.getConfig());
        validateForTest(tempSource);
        return testDetailed(tempSource);
    }

    /** The row for work that waits for the network: read shortly, with no connection held afterwards. */
    private LogSource load(Long id) {
        requireNoTransaction();
        return readOnlyTransaction.execute(status -> get(id));
    }

    /** The stored source as the request would leave it. */
    private static LogSource candidate(LogSource stored, LogSourceUpdateRequest request) {
        return LogSource.builder()
                .id(stored.getId())
                .workspaceId(stored.getWorkspaceId())
                .projectId(stored.getProjectId())
                .name(request.getName())
                .type(request.getType())
                .config(restoreMasked(stored, request))
                .enabled(request.isEnabled())
                .build();
    }

    /** Clients receive secrets masked; restoring is only allowed when the target identity is unchanged. */
    private static String restoreMasked(LogSource stored, LogSourceUpdateRequest request) {
        if (stored.isSecretUnreadable() && SourceConfigSecrets.containsMask(request.getConfig())) {
            throw new CollectorException(
                    "Stored credentials could not be decrypted; re-enter them",
                    SourceConfigSecrets.CODE_SECRET_UNREADABLE);
        }
        return SourceConfigSecrets.restoreMasked(
                request.getType(), request.getConfig(), stored.getType(), stored.getConfig());
    }

    private static void requireReadableSecrets(LogSource source) {
        if (source.isSecretUnreadable()) {
            throw new CollectorException(
                    "Stored credentials could not be decrypted; edit the source and re-enter them",
                    SourceConfigSecrets.CODE_SECRET_UNREADABLE);
        }
    }

    /**
     * Validating and testing resolve the SSH host. In a transaction, also one of the caller, that would
     * hold a database connection for as long as a dead name server takes to answer, and a few requests
     * would use up the pool.
     */
    private static void requireNoTransaction() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            throw new IllegalStateException("A source must not be validated or tested inside a transaction");
        }
    }

    /** Somebody else changed the row after it was read for the validation: nothing unvalidated is saved. */
    private static void requireValidated(LogSource validated, LogSourceType type, String config) {
        if (validated.getType() != type || !sameConfig(validated.getConfig(), config)) {
            throw new ConflictException("The source was changed in the meantime. Load it again and retry.",
                    CODE_SOURCE_CHANGED);
        }
    }

    private static boolean sameConfig(String a, String b) {
        if (Objects.equals(a, b)) {
            return true;
        }
        if (a == null || b == null) {
            return false;
        }
        try {
            return JSON.readTree(a).equals(JSON.readTree(b));
        } catch (Exception ex) {
            return false;
        }
    }

    private ConnectionTestResult testDetailed(LogSource source) {
        ConnectionTestResult result = orchestrator.testSourceDetailed(source);
        return result != null ? result : ConnectionTestResult.of(orchestrator.testSource(source));
    }

    /**
     * Refuses types that read with the server's own access in a workspace that may not (403). Comes
     * before any look at the config, so the answer says nothing about the server.
     */
    private void requireTypeAllowed(LogSourceType type, Long workspaceId) {
        if (type != null && type.usesHostResources() && !permissions.allowed(workspaceId)) {
            throw new ForbiddenException("This workspace may not use sources of type " + type,
                    HostSourcePermissions.CODE_SOURCE_TYPE_NOT_ALLOWED);
        }
    }

    /**
     * Validates source config before persisting or enabling:
     * - secret keys (inside objects or arrays) must hold strings or {@code null} (400 INVALID_SOURCE_CONFIG);
     * - LOCAL_FILE paths must lie inside the configured allow-list (400 LOCAL_FILE_PATH_NOT_ALLOWED);
     * - SSH configs must have a confirmed hostKeyFingerprint, valid mode/path/containerId, no
     *   privateKeyPath, and an allowed target address (400 SSH_TARGET_NOT_ALLOWED).
     */
    private void validate(LogSource source) {
        SourceConfigSecrets.validateSecretValues(source.getConfig());
        if (source.getType() == LogSourceType.LOCAL_FILE) {
            localFilePathPolicy.requireAllowed(configValue(source.getConfig(), "logFilePath"));
        } else if (source.getType() == LogSourceType.SSH) {
            SshSourceConfig sshConfig = SshSourceConfig.parseForPersistence(source.getConfig());
            sshTargetPolicy.resolveAndRequireAllowed(sshConfig.host(), source.getWorkspaceId());
        }
    }

    private void validateForTest(LogSource source) {
        SourceConfigSecrets.validateSecretValues(source.getConfig());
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
            throw new CollectorException("Invalid source config", SourceConfigSecrets.CODE_INVALID_SOURCE_CONFIG, ex);
        }
    }
}
