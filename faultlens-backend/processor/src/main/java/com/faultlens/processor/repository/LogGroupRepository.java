package com.faultlens.processor.repository;

import com.faultlens.common.enums.GroupStatus;
import com.faultlens.common.enums.Severity;
import com.faultlens.processor.model.LogGroup;
import java.util.Collection;
import java.util.Optional;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

/**
 * Reads only, and every query names its project (P11 / 7). Groups are written by SQL (the
 * processor's LogGroupingService, the API's group services), never through the entity.
 */
public interface LogGroupRepository extends Repository<LogGroup, Long> {
    Optional<LogGroup> findByIdAndProjectId(Long id, Long projectId);

    /**
     * Groups of a project in the given statuses, optionally of one severity and assignee (P10 / 2.1,
     * 2.2). Merged groups are left out: their entries go to the target. Sorted by the pageable.
     *
     * <p>{@code assignee} is the name shown for the assignee and {@code assigneeUserId} the account
     * that has this name now, if any: groups of an account are found by its id, so a rename does not
     * lose them, and the stored name only counts for groups whose account is gone. A group without a
     * stored name is not assigned, whatever its id says.
     */
    @Query("select g from LogGroup g where g.projectId = :projectId"
            + " and g.status in :statuses and g.mergedIntoId is null"
            + " and (:severity is null or g.severity = :severity)"
            + " and (:assignee is null or (g.assignee is not null and g.assigneeUserId = :assigneeUserId)"
            + " or (g.assigneeUserId is null and g.assignee = :assignee))")
    Page<LogGroup> search(@Param("projectId") Long projectId, @Param("statuses") Collection<GroupStatus> statuses,
                          @Param("severity") Severity severity, @Param("assignee") String assignee,
                          @Param("assigneeUserId") Long assigneeUserId, Pageable pageable);
}
