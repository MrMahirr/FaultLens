package com.faultlens.collector.repository;

import com.faultlens.collector.mapper.SourceConfigSecrets;
import com.faultlens.collector.model.LogSource;
import com.faultlens.common.crypto.SecretCipher;
import com.faultlens.common.crypto.SecretDecryptionException;
import jakarta.persistence.EntityManager;
import java.util.List;
import java.util.Optional;
import lombok.extern.slf4j.Slf4j;
import org.springframework.transaction.annotation.Transactional;

/**
 * Spring Data fragment implementation for {@link LogSourceEncryptedRepository} (discovered by its
 * {@code Impl} suffix).
 *
 * <p>Entities returned from reads and writes are detached before plain-text secrets are placed on
 * {@link LogSource#getConfig()}, so Hibernate dirty checking can never flush plain text back to
 * {@code log_sources}. When a stored secret cannot be decrypted, the source is returned with
 * {@link LogSource#isSecretUnreadable()} set to {@code true} and its raw encrypted config intact so
 * other sources, listing, disabling, deleting and credential re-entry keep working.
 */
@Slf4j
class LogSourceEncryptedRepositoryImpl implements LogSourceEncryptedRepository {
    private static final String FIND_ENABLED_SQL = "select s.* from log_sources s where s.enabled = true and exists "
            + "(select 1 from projects p join workspaces w on w.id = p.workspace_id "
            + "where p.id = s.project_id and p.deleted_at is null and w.deleted_at is null)";

    private final EntityManager entityManager;
    private final SecretCipher secretCipher;

    LogSourceEncryptedRepositoryImpl(EntityManager entityManager, SecretCipher secretCipher) {
        this.entityManager = entityManager;
        this.secretCipher = secretCipher;
    }

    @Override
    @Transactional
    public LogSource save(LogSource source) {
        String plainConfig = source.getConfig();
        boolean unreadable = source.isSecretUnreadable();
        String storedConfig = unreadable
                ? SourceConfigSecrets.encryptUnencryptedSecrets(plainConfig, source.getProjectId(), secretCipher)
                : SourceConfigSecrets.encryptSecrets(plainConfig, source.getProjectId(), secretCipher);

        LogSource toPersist = copyForPersistence(source, storedConfig);
        LogSource persisted;
        if (toPersist.getId() == null) {
            entityManager.persist(toPersist);
            persisted = toPersist;
        } else {
            persisted = entityManager.merge(toPersist);
        }
        entityManager.flush();
        entityManager.detach(persisted);
        persisted.setConfig(unreadable ? storedConfig : plainConfig);
        persisted.setSecretUnreadable(unreadable);
        return persisted;
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<LogSource> findByIdAndProjectId(Long id, Long projectId) {
        List<LogSource> found = entityManager.createQuery(
                        "select s from LogSource s where s.id = :id and s.projectId = :projectId", LogSource.class)
                .setParameter("id", id)
                .setParameter("projectId", projectId)
                .getResultList();
        return found.isEmpty() ? Optional.empty() : Optional.of(detachAndDecrypt(found.getFirst()));
    }

    @Override
    @Transactional(readOnly = true)
    public List<LogSource> findByProjectId(Long projectId) {
        List<LogSource> found = entityManager.createQuery(
                        "select s from LogSource s where s.projectId = :projectId", LogSource.class)
                .setParameter("projectId", projectId)
                .getResultList();
        return found.stream().map(this::detachAndDecrypt).toList();
    }

    @Override
    @Transactional(readOnly = true)
    @SuppressWarnings("unchecked")
    public List<LogSource> findByEnabledTrue() {
        List<LogSource> found = entityManager.createNativeQuery(FIND_ENABLED_SQL, LogSource.class).getResultList();
        return found.stream().map(this::detachAndDecrypt).toList();
    }

    private LogSource detachAndDecrypt(LogSource source) {
        entityManager.detach(source);
        try {
            String decrypted = SourceConfigSecrets.decryptSecrets(
                    source.getConfig(), source.getProjectId(), secretCipher);
            source.setConfig(decrypted);
            source.setSecretUnreadable(false);
        } catch (SecretDecryptionException ex) {
            log.warn("Could not decrypt stored secret for log source {} (project {}): {}",
                    source.getId(), source.getProjectId(), ex.getMessage());
            source.setSecretUnreadable(true);
        }
        return source;
    }

    private static LogSource copyForPersistence(LogSource source, String storedConfig) {
        return LogSource.builder()
                .id(source.getId())
                .workspaceId(source.getWorkspaceId())
                .projectId(source.getProjectId())
                .name(source.getName())
                .type(source.getType())
                .config(storedConfig)
                .enabled(source.isEnabled())
                .createdAt(source.getCreatedAt())
                .lastSeenAt(source.getLastSeenAt())
                .status(source.getStatus())
                .lastError(source.getLastError())
                .lastErrorAt(source.getLastErrorAt())
                .collectorInstance(source.getCollectorInstance())
                .build();
    }
}
