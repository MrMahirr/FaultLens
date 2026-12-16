package com.faultlens.api.repository;

import com.faultlens.api.model.AlarmRule;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

/** Every access names its project; see {@link AlarmRepository} for why this is no JpaRepository. */
public interface AlarmRuleRepository extends Repository<AlarmRule, Long> {
    /**
     * Stores a rule in the project set on it. Not scoped by itself: pass only a new entity or one read
     * through this repository. One built by hand with the id of an existing row would be merged into
     * that row; ProjectMoveGuard refuses that if its workspace or project differs from the row's.
     */
    AlarmRule save(AlarmRule rule);

    Optional<AlarmRule> findByIdAndProjectId(Long id, Long projectId);

    /** The rules that run: enabled, and of a project and workspace that are not deleted. */
    @Query("select r from AlarmRule r where r.projectId = :projectId and r.enabled = true and exists "
            + "(select 1 from Project p, Workspace w where p.id = r.projectId and p.deletedAt is null "
            + "and w.id = p.workspaceId and w.deletedAt is null)")
    List<AlarmRule> findByProjectIdAndEnabledTrue(@Param("projectId") Long projectId);

    List<AlarmRule> findByProjectIdOrderByCreatedAtDesc(Long projectId);

    @Modifying
    @Query("delete from AlarmRule r where r.id = :id and r.projectId = :projectId")
    int deleteByIdAndProjectId(@Param("id") Long id, @Param("projectId") Long projectId);
}
