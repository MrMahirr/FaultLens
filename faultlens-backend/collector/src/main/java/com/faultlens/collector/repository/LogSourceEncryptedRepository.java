package com.faultlens.collector.repository;

import com.faultlens.collector.model.LogSource;
import java.util.List;
import java.util.Optional;
import org.springframework.transaction.annotation.Transactional;

/**
 * Persistence boundary for {@link LogSource} rows that encrypts secret JSON fields on write and
 * decrypts them on read (P11 / 22A) so callers keep working on plain text.
 */
public interface LogSourceEncryptedRepository {
    /**
     * Stores a source in the project set on it, encrypting any secret fields in {@code config}.
     * Not scoped by itself: pass only a new entity or one read through this repository. One built
     * by hand with the id of an existing row would be merged into that row; ProjectMoveGuard
     * refuses that if its workspace or project differs from the row's.
     */
    @Transactional
    LogSource save(LogSource source);

    @Transactional(readOnly = true)
    Optional<LogSource> findByIdAndProjectId(Long id, Long projectId);

    @Transactional(readOnly = true)
    List<LogSource> findByProjectId(Long projectId);

    /**
     * Finds enabled log sources of all projects that are not deleted: an instance collects whatever
     * source it gets the lease of, and the events carry the project of their source.
     */
    @Transactional(readOnly = true)
    List<LogSource> findByEnabledTrue();
}
