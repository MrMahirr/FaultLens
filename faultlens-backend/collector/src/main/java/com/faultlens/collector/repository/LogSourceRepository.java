package com.faultlens.collector.repository;

import com.faultlens.collector.model.LogSource;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

/**
 * Every access of a request names its project (P11 / 7). Extends {@link Repository} and not
 * JpaRepository, so there is no findAll(), findById() or deleteAll() over the sources of all
 * projects. The collector itself runs the sources of every project; its methods are at the end.
 */
public interface LogSourceRepository extends Repository<LogSource, Long> {
    /**
     * Stores a source in the project set on it. Not scoped by itself: pass only a new entity or one read
     * through this repository. One built by hand with the id of an existing row would be merged into
     * that row; ProjectMoveGuard refuses that if its workspace or project differs from the row's.
     */
    LogSource save(LogSource source);

    Optional<LogSource> findByIdAndProjectId(Long id, Long projectId);

    List<LogSource> findByProjectId(Long projectId);

    /** Which of these sources exist in the project. */
    @Query("select s.id from LogSource s where s.projectId = :projectId and s.id in :ids")
    List<Long> findIdsInProject(@Param("projectId") Long projectId, @Param("ids") Collection<Long> ids);

    @Modifying
    @Query("delete from LogSource s where s.id = :id and s.projectId = :projectId")
    int deleteByIdAndProjectId(@Param("id") Long id, @Param("projectId") Long projectId);

    /* ── Collector: deliberately without a project ──────────── */

    /**
     * Finds enabled log sources of all projects that are not deleted: an instance collects whatever source it gets the
     * lease of, and the events carry the project of their source.
     */
    @Query(value = "select s.* from log_sources s where s.enabled = true and exists "
            + "(select 1 from projects p join workspaces w on w.id = p.workspace_id "
            + "where p.id = s.project_id and p.deleted_at is null and w.deleted_at is null)", nativeQuery = true)
    List<LogSource> findByEnabledTrue();

    /**
     * Writes only last_seen_at, and never moves it backwards. Unlike save(entity) this cannot
     * overwrite a concurrent edit of the source's name, config or enabled flag.
     *
     * <p>No project in the statement, like in the two health updates below: the collector writes the
     * state of sources it runs itself, by the id it read from the source list. No id of a request gets
     * here unchecked. The caller sets the scope of the source's project; in any other one the database
     * finds no row.
     */
    @Modifying
    @Transactional
    @Query("update LogSource s set s.lastSeenAt = :seenAt where s.id = :id and (s.lastSeenAt is null or s.lastSeenAt < :seenAt)")
    int touchLastSeenAt(@Param("id") Long id, @Param("seenAt") Instant seenAt);

    /** Health transition without an error (CONNECTED / IDLE); keeps the last error for display. */
    @Modifying
    @Transactional
    @Query(value = "update log_sources set status = :status, collector_instance = :instance where id = :id",
            nativeQuery = true)
    int updateStatus(@Param("id") Long id, @Param("status") String status, @Param("instance") String instance);

    /** The adapter failed. */
    @Modifying
    @Transactional
    @Query(value = "update log_sources set status = 'ERROR', last_error = :error, last_error_at = :at, "
            + "collector_instance = :instance where id = :id", nativeQuery = true)
    int recordError(@Param("id") Long id, @Param("error") String error, @Param("at") Instant at,
                    @Param("instance") String instance);
}
