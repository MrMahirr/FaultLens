package com.faultlens.processor.repository;

import com.faultlens.processor.model.LogEntry;
import java.time.Instant;
import java.util.List;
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
public interface LogEntryRepository extends Repository<LogEntry, Long>, LogEntrySearch {
    /** Stores new entries in the project set on each of them. */
    <S extends LogEntry> List<S> saveAll(Iterable<S> entries);

    Optional<LogEntry> findByIdAndProjectId(Long id, Long projectId);

    /**
     * Finds entries belonging to a group.
     */
    Page<LogEntry> findByProjectIdAndGroupId(Long projectId, Long groupId, Pageable pageable);

    /**
     * Deletes all entries for a specific source id.
     */
    @Modifying
    @Query("DELETE FROM LogEntry e WHERE e.projectId = :projectId AND e.sourceId = :sourceId")
    int deleteByProjectIdAndSourceId(@Param("projectId") Long projectId, @Param("sourceId") Long sourceId);

    /**
     * Counts entries by severity since a timestamp.
     */
    @Query(value = "SELECT severity, COUNT(*) as count FROM log_entries_scoped "
            + "WHERE project_id = :projectId AND timestamp > :since GROUP BY severity", nativeQuery = true)
    List<Object[]> countBySeverityGroupSince(@Param("projectId") Long projectId, @Param("since") Instant since);
}
