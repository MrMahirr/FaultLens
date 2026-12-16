package com.faultlens.api.repository;

import com.faultlens.api.model.ApiKey;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

/**
 * Managing keys names the project; see {@link AlarmRepository} for why this is no JpaRepository.
 * The two methods of the authentication filter, at the end, cannot.
 */
public interface ApiKeyRepository extends Repository<ApiKey, Long> {
    /**
     * Stores a key in the project set on it. Not scoped by itself: pass only a new entity or one read
     * through this repository. One built by hand with the id of an existing row would be merged into
     * that row; ProjectMoveGuard refuses that if its workspace or project differs from the row's.
     */
    ApiKey save(ApiKey key);

    Optional<ApiKey> findByIdAndProjectId(Long id, Long projectId);

    List<ApiKey> findByProjectIdOrderByCreatedAtDesc(Long projectId);

    /* ── Authentication: deliberately without a project ─────── */

    /** The project of a request with a key is the key's, so it is only known after this lookup. */
    @Query("select k from ApiKey k where k.prefix = :prefix and exists "
            + "(select 1 from Project p, Workspace w where p.id = k.projectId and p.deletedAt is null "
            + "and w.id = p.workspaceId and w.deletedAt is null)")
    Optional<ApiKey> findByPrefix(@Param("prefix") String prefix);

    /**
     * Usage stamp without loading the entity (called from the auth filter, in the scope of the key's
     * project). The id is the one of the key that was just verified, never one of the request.
     */
    @Transactional
    @Modifying
    @Query("update ApiKey k set k.lastUsedAt = :at, k.lastUsedIp = :ip where k.id = :id")
    int markUsed(@Param("id") Long id, @Param("at") Instant at, @Param("ip") String ip);
}
