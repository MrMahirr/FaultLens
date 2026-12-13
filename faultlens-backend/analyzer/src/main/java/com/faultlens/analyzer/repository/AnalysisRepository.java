package com.faultlens.analyzer.repository;

import com.faultlens.analyzer.model.Analysis;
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
public interface AnalysisRepository extends Repository<Analysis, Long> {
    /** Stores a new analysis in the project set on it. */
    Analysis save(Analysis analysis);

    Optional<Analysis> findByIdAndProjectId(Long id, Long projectId);

    Page<Analysis> findByProjectId(Long projectId, Pageable pageable);

    Page<Analysis> findByProjectIdAndSourceId(Long projectId, Long sourceId, Pageable pageable);

    /**
     * Finds analyses by group id.
     */
    List<Analysis> findByProjectIdAndLogGroupIdOrderByAnalyzedAtDesc(Long projectId, Long logGroupId);

    /**
     * Finds the most recent analysis for a group.
     */
    Optional<Analysis> findFirstByProjectIdAndLogGroupIdOrderByAnalyzedAtDesc(Long projectId, Long logGroupId);

    /** Deletes the project's whole history. */
    @Modifying
    @Query("delete from Analysis a where a.projectId = :projectId")
    int deleteByProjectId(@Param("projectId") Long projectId);

    /**
     * Deletes analyses by source id.
     */
    @Modifying
    @Query("delete from Analysis a where a.projectId = :projectId and a.sourceId = :sourceId")
    int deleteByProjectIdAndSourceId(@Param("projectId") Long projectId, @Param("sourceId") Long sourceId);
}
