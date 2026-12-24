package com.faultlens.api.repository;

import com.faultlens.api.model.Alarm;
import com.faultlens.api.model.AlarmStatus;
import com.faultlens.common.enums.Severity;
import java.util.Collection;
import java.util.Optional;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

/**
 * Every access names its project (P11 / 7). Extends {@link Repository} and not JpaRepository, so
 * there is no findAll(), findById() or deleteAll() that would reach the rows of all projects.
 */
public interface AlarmRepository extends Repository<Alarm, Long> {
    /**
     * Stores an alarm in the project set on it. Not scoped by itself: pass only a new entity or one read
     * through this repository. One built by hand with the id of an existing row would be merged into
     * that row; ProjectMoveGuard refuses that if its workspace or project differs from the row's.
     */
    Alarm save(Alarm alarm);

    Optional<Alarm> findByIdAndProjectId(Long id, Long projectId);

    /** Alarms of a project, optionally of one status and severity. Sorted by the pageable. */
    @Query("select a from Alarm a where a.projectId = :projectId"
            + " and (:status is null or a.status = :status)"
            + " and (:severity is null or a.severity = :severity)")
    Page<Alarm> search(@Param("projectId") Long projectId, @Param("status") AlarmStatus status,
                       @Param("severity") Severity severity, Pageable pageable);

    long countByProjectIdAndStatus(Long projectId, AlarmStatus status);

    long countByProjectIdAndStatusInAndSeverity(Long projectId, Collection<AlarmStatus> statuses, Severity severity);

    @Modifying
    @Query("delete from Alarm a where a.id = :id and a.projectId = :projectId")
    int deleteByIdAndProjectId(@Param("id") Long id, @Param("projectId") Long projectId);
}
