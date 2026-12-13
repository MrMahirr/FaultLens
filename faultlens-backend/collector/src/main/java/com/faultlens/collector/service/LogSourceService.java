package com.faultlens.collector.service;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import com.faultlens.collector.adapter.LocalFilePathPolicy;
import com.faultlens.collector.mapper.SourceConfigSecrets;
import com.faultlens.collector.dto.LogSourceCreateRequest;
import com.faultlens.collector.dto.LogSourceUpdateRequest;
import com.faultlens.collector.mapper.LogSourceMapper;
import com.faultlens.collector.model.LogSource;
import com.faultlens.collector.repository.LogSourceRepository;
import com.faultlens.common.enums.LogSourceType;
import com.faultlens.common.exception.CollectorException;
import com.faultlens.common.exception.ResourceNotFoundException;
import com.faultlens.common.tenant.TenantContext;
import com.faultlens.common.tenant.TenantScope;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
@Transactional
public class LogSourceService {
    private final LogSourceRepository repository;
    private final CollectorOrchestrator orchestrator;
    private final LogSourceMapper mapper;
    private final LocalFilePathPolicy localFilePathPolicy;

    private static final ObjectMapper JSON = new ObjectMapper();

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
        validate(source);
        TenantScope tenant = TenantContext.requireProjectScope();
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
    public LogSource update(Long id, LogSourceUpdateRequest request) {
        LogSource existing = get(id);
        // Clients receive secrets masked; a mask sent back means "keep the stored value".
        request.setConfig(SourceConfigSecrets.restoreMasked(request.getConfig(), existing.getConfig()));
        mapper.updateEntity(existing, request);
        return saveAndRestart(id, existing);
    }

    /**
     * Updates a log source and restarts streaming when needed.
     */
    public LogSource update(Long id, LogSource source) {
        LogSource existing = get(id);
        existing.setName(source.getName());
        existing.setType(source.getType());
        existing.setConfig(SourceConfigSecrets.restoreMasked(source.getConfig(), existing.getConfig()));
        existing.setEnabled(source.isEnabled());
        return saveAndRestart(id, existing);
    }

    /**
     * Deletes a log source and stops its stream. The source is looked up first: an id of another
     * project must not stop the collection there.
     */
    public void delete(Long id) {
        get(id);
        orchestrator.stopSource(id);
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
    public LogSource enable(Long id) {
        LogSource source = get(id);
        source.setEnabled(true);
        LogSource saved = repository.save(source);
        orchestrator.startSource(saved);
        return saved;
    }

    /**
     * Disables a source and stops streaming.
     */
    public LogSource disable(Long id) {
        LogSource source = get(id);
        source.setEnabled(false);
        orchestrator.stopSource(id);
        return repository.save(source);
    }

    /**
     * Tests source connectivity for an existing source.
     */
    @Transactional(readOnly = true)
    public boolean testConnection(Long id) {
        return orchestrator.testSource(get(id));
    }

    /**
     * Tests source connectivity before saving.
     */
    public boolean testConnection(LogSourceCreateRequest request) {
        LogSource tempSource = new LogSource();
        tempSource.setType(request.getType());
        tempSource.setConfig(request.getConfig());
        return orchestrator.testSource(tempSource);
    }

    private LogSource saveAndRestart(Long id, LogSource source) {
        validate(source);
        LogSource saved = repository.save(source);
        orchestrator.stopSource(id);
        if (saved.isEnabled()) {
            orchestrator.startSource(saved);
        }
        return saved;
    }

    /**
     * Rejects LOCAL_FILE sources outside the allowed directories (400 LOCAL_FILE_PATH_NOT_ALLOWED).
     */
    private void validate(LogSource source) {
        if (source.getType() != LogSourceType.LOCAL_FILE) {
            return;
        }
        localFilePathPolicy.requireAllowed(configValue(source.getConfig(), "logFilePath"));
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
