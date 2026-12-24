package com.faultlens.api.service;

import com.faultlens.api.dto.LogGroupDtos.AssignableUser;
import com.faultlens.api.dto.LogGroupDtos.LogGroupCommentDto;
import com.faultlens.api.model.LogGroupEventType;
import com.faultlens.api.security.Actor;
import com.faultlens.api.workspace.MembershipService;
import com.faultlens.api.workspace.ProjectUser;
import com.faultlens.common.dto.LogGroupDto;
import com.faultlens.common.exception.ConflictException;
import com.faultlens.common.exception.FaultLensException;
import com.faultlens.common.exception.ResourceNotFoundException;
import com.faultlens.common.tenant.TenantContext;
import com.faultlens.processor.model.LogGroup;
import io.micrometer.core.instrument.Metrics;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Working on a log group together (P10 / 2.2, ADR 0004): assignment, comments, merges. Every
 * change is written to the group's timeline ({@code log_group_events}).
 *
 * <p>Writes go through SQL, never through the managed {@link LogGroup}: Hibernate would flush
 * every column at commit and overwrite the count the processor may have written meanwhile.
 */
@Service
public class LogGroupCollaborationService {
    /** The author under their current name while active, null + author_deleted=true when deleted, otherwise as stored. */
    private static final String COMMENT_COLUMNS = "c.id, c.group_id, "
            + "CASE WHEN (SELECT u.deleted_at FROM users u WHERE u.id = c.author_user_id) IS NOT NULL THEN NULL "
            + "ELSE COALESCE((SELECT u.username FROM users u WHERE u.id = c.author_user_id), c.author) END AS author, "
            + "COALESCE((SELECT u.deleted_at IS NOT NULL FROM users u WHERE u.id = c.author_user_id), FALSE) AS author_deleted, "
            + "c.body, c.created_at, c.edited_at";
    private static final RowMapper<LogGroupCommentDto> COMMENT = (rs, row) -> new LogGroupCommentDto(
            rs.getLong("id"), rs.getLong("group_id"), rs.getString("author"), rs.getBoolean("author_deleted"),
            rs.getString("body"), rs.getTimestamp("created_at").toInstant(),
            rs.getTimestamp("edited_at") == null ? null : rs.getTimestamp("edited_at").toInstant());

    private final LogGroupTimeline timeline;
    private final MembershipService memberships;
    private final JdbcTemplate jdbc;
    private final LogGroupPresenter presenter;
    private final InAppNotificationService notifications;

    public LogGroupCollaborationService(LogGroupTimeline timeline, MembershipService memberships,
                                        JdbcTemplate jdbc, LogGroupPresenter presenter,
                                        InAppNotificationService notifications) {
        this.timeline = timeline;
        this.memberships = memberships;
        this.jdbc = jdbc;
        this.presenter = presenter;
        this.notifications = notifications;
    }

    /* ── Assignment ─────────────────────────────────────────── */

    /** Everyone a group of the current project can be assigned to: who has access to it, by name. */
    @Transactional(readOnly = true)
    public List<AssignableUser> assignableUsers() {
        return memberships.users(TenantContext.requireProjectId()).stream()
                .map(user -> new AssignableUser(user.username())).toList();
    }

    /**
     * Assigns the group to {@code assignee} (a user with access to the project; 400 UNKNOWN_USER
     * otherwise, whether or not the account exists) or, with null/blank, unassigns it. Assigning to
     * the current assignee again is 409. The new assignee is notified in-app after commit, unless
     * they assigned themselves.
     */
    @Transactional
    public LogGroupDto assign(Long id, String assignee, Actor actor) {
        LogGroup group = find(id);
        String requested = assignee == null || assignee.isBlank() ? null : assignee.trim();
        ProjectUser target = requested == null ? null : memberships.user(group.getProjectId(), requested)
                .orElseThrow(() -> new FaultLensException("No such user: " + requested, "UNKNOWN_USER"));
        String targetName = target == null ? null : target.username();
        // Without a name nobody is assigned, even if an id was left behind (see AccountNames).
        boolean assigned = group.getAssignee() != null;
        boolean unchanged = target == null ? !assigned
                : assigned && Objects.equals(group.getAssigneeUserId(), target.id());
        if (unchanged) {
            throw new ConflictException(target == null ? "Log group is not assigned"
                    : "Log group is already assigned to " + targetName, "GROUP_ASSIGNEE_UNCHANGED");
        }
        Instant now = now();
        jdbc.update("UPDATE log_groups SET assignee = ?, assignee_user_id = ?, assigned_at = ? WHERE id = ? AND project_id = ?",
                targetName, target == null ? null : target.id(), target == null ? null : Timestamp.from(now),
                id, group.getProjectId());
        timeline.write(id, target == null ? LogGroupEventType.UNASSIGNED : LogGroupEventType.ASSIGNED, actor,
                LogGroupTimeline.Details.assignee(targetName, target == null ? null : target.id()), now);
        Metrics.counter("faultlens.log_groups.assignments", "assigned", String.valueOf(target != null)).increment();

        if (target != null && !actor.is(target.id())) {
            afterCommit(() -> notifications.notifyAssigned(
                    group.getProjectId(), target.id(), id, group.getFirstMessage(), actor.name()));
        }
        LogGroupDto dto = presenter.present(group);
        dto.setAssignee(targetName);
        dto.setAssignedAt(target == null ? null : now);
        return dto;
    }

    /* ── Comments ───────────────────────────────────────────── */

    /** The group's comments, oldest first (a conversation). */
    @Transactional(readOnly = true)
    public List<LogGroupCommentDto> comments(Long groupId) {
        LogGroup group = find(groupId);
        return jdbc.query("SELECT " + COMMENT_COLUMNS + " FROM log_group_comments c "
                + "WHERE c.group_id = ? AND c.project_id = ? ORDER BY c.created_at, c.id",
                COMMENT, groupId, group.getProjectId());
    }

    @Transactional
    public LogGroupCommentDto addComment(Long groupId, String body, Actor author) {
        LogGroup group = find(groupId);
        Instant now = now();
        // Workspace and project come from the group's row, so a comment can never be in another one.
        List<LogGroupCommentDto> added = jdbc.query("""
                INSERT INTO log_group_comments AS c
                       (workspace_id, project_id, group_id, author, author_user_id, body, created_at)
                SELECT g.workspace_id, g.project_id, g.id, ?::text, ?::bigint, ?::text, ?::timestamptz
                  FROM log_groups g
                 WHERE g.id = ? AND g.project_id = ?
                RETURNING %s
                """.formatted(COMMENT_COLUMNS), COMMENT, author.name(), author.userId(), body.strip(),
                Timestamp.from(now), groupId, group.getProjectId());
        if (added.isEmpty()) {
            throw notFound(groupId); // removed meanwhile (retention)
        }
        event(groupId, LogGroupEventType.COMMENTED, author, null, now);
        return added.getFirst();
    }

    /**
     * Only the author edits a comment (403 otherwise). The author is the account, not the name: a
     * rename changes nothing, and a new account with an old name gets no rights. A comment without
     * a known account (deleted, or from before V31 and not matched) cannot be edited by anyone.
     */
    @Transactional
    public LogGroupCommentDto editComment(Long groupId, Long commentId, String body, Actor actor) {
        long projectId = TenantContext.requireProjectId();
        if (!actor.is(authorOf(projectId, groupId, commentId))) {
            throw new AccessDeniedException("Only the author can edit a comment");
        }
        return jdbc.query("""
                UPDATE log_group_comments c SET body = ?, edited_at = ?
                 WHERE c.id = ? AND c.group_id = ? AND c.project_id = ?
                RETURNING %s
                """.formatted(COMMENT_COLUMNS), COMMENT, body.strip(), Timestamp.from(now()),
                commentId, groupId, projectId).stream().findFirst().orElseThrow(() -> commentNotFound(commentId));
    }

    /** The author (see {@link #editComment}) or an admin of the project deletes a comment (403 otherwise). */
    @Transactional
    public void deleteComment(Long groupId, Long commentId, Actor actor, boolean admin) {
        long projectId = TenantContext.requireProjectId();
        if (!actor.is(authorOf(projectId, groupId, commentId)) && !admin) {
            throw new AccessDeniedException("Only the author or an admin can delete a comment");
        }
        jdbc.update("DELETE FROM log_group_comments WHERE id = ? AND group_id = ? AND project_id = ?",
                commentId, groupId, projectId);
    }

    /* ── Merge ──────────────────────────────────────────────── */

    /**
     * Merges {@code sourceId} into {@code targetId}: new entries of the source go to the target
     * (processor, LogGroupingService); past entries stay where they are. Groups already merged
     * into the source are re-pointed to the target, so merges never chain. Undo with
     * {@link #unmerge}. Both groups must be in the current project; one of another project is as
     * unknown as a missing one.
     */
    @Transactional
    public LogGroupDto merge(Long sourceId, Long targetId, Actor actor) {
        if (sourceId.equals(targetId)) {
            throw new FaultLensException("A group cannot be merged into itself", "INVALID_MERGE");
        }
        long projectId = TenantContext.requireProjectId();
        // Locked in fingerprint order, like the processor's upsert: no deadlock with log batches.
        Map<Long, Long> mergedInto = new HashMap<>();
        jdbc.query("SELECT id, merged_into_id FROM log_groups WHERE id IN (?, ?) AND project_id = ?"
                        + " ORDER BY fingerprint FOR UPDATE",
                rs -> {
                    mergedInto.put(rs.getLong("id"), (Long) rs.getObject("merged_into_id"));
                }, sourceId, targetId, projectId);
        if (!mergedInto.containsKey(sourceId)) {
            throw notFound(sourceId);
        }
        if (!mergedInto.containsKey(targetId)) {
            throw notFound(targetId);
        }
        if (mergedInto.get(sourceId) != null) {
            throw new ConflictException("Log group " + sourceId + " is already merged into " + mergedInto.get(sourceId),
                    "GROUP_ALREADY_MERGED");
        }
        if (mergedInto.get(targetId) != null) {
            throw new FaultLensException("Log group " + targetId + " is merged into " + mergedInto.get(targetId)
                    + "; merge into that group instead", "INVALID_MERGE");
        }
        Instant now = now();
        Timestamp at = Timestamp.from(now);
        List<Long> repointed = jdbc.queryForList(
                "UPDATE log_groups SET merged_into_id = ?, merged_at = ? WHERE merged_into_id = ? AND project_id = ?"
                        + " RETURNING id",
                Long.class, targetId, at, sourceId, projectId);
        jdbc.update("UPDATE log_groups SET merged_into_id = ?, merged_at = ? WHERE id = ? AND project_id = ?",
                targetId, at, sourceId, projectId);

        event(sourceId, LogGroupEventType.MERGED, actor, targetId, now);
        event(targetId, LogGroupEventType.MERGED_FROM, actor, sourceId, now);
        for (Long child : repointed) {
            event(child, LogGroupEventType.MERGED, actor, targetId, now);
            event(targetId, LogGroupEventType.MERGED_FROM, actor, child, now);
        }
        Metrics.counter("faultlens.log_groups.merges", "action", "merge").increment();
        return withMerge(sourceId, targetId, now);
    }

    /** Undoes a merge: the group gets its own new entries again (entries routed meanwhile stay). */
    @Transactional
    public LogGroupDto unmerge(Long id, Actor actor) {
        long projectId = TenantContext.requireProjectId();
        List<Long> rows = jdbc.query("SELECT merged_into_id FROM log_groups WHERE id = ? AND project_id = ? FOR UPDATE",
                (rs, row) -> (Long) rs.getObject("merged_into_id"), id, projectId);
        if (rows.isEmpty()) {
            throw notFound(id);
        }
        Long target = rows.getFirst();
        if (target == null) {
            throw new ConflictException("Log group " + id + " is not merged", "GROUP_NOT_MERGED");
        }
        Instant now = now();
        jdbc.update("UPDATE log_groups SET merged_into_id = NULL, merged_at = NULL WHERE id = ? AND project_id = ?",
                id, projectId);
        event(id, LogGroupEventType.UNMERGED, actor, target, now);
        event(target, LogGroupEventType.UNMERGED, actor, id, now);
        Metrics.counter("faultlens.log_groups.merges", "action", "unmerge").increment();
        return withMerge(id, null, null);
    }

    /* ── Helpers ────────────────────────────────────────────── */

    private LogGroupDto withMerge(Long id, Long target, Instant at) {
        LogGroupDto dto = presenter.present(find(id));
        dto.setMergedIntoId(target);
        dto.setMergedAt(at);
        return dto;
    }

    private void event(Long groupId, LogGroupEventType type, Actor actor, Long related, Instant at) {
        timeline.write(groupId, type, actor, LogGroupTimeline.Details.related(related), at);
    }

    /** The account that wrote the comment, null if unknown; 404 COMMENT_NOT_FOUND without the comment. */
    private Long authorOf(long projectId, Long groupId, Long commentId) {
        List<Long> found = jdbc.queryForList("SELECT author_user_id FROM log_group_comments"
                + " WHERE id = ? AND group_id = ? AND project_id = ?", Long.class, commentId, groupId, projectId);
        if (found.isEmpty()) {
            throw commentNotFound(commentId);
        }
        return found.getFirst();
    }

    private static ResourceNotFoundException commentNotFound(Long commentId) {
        return new ResourceNotFoundException("Comment not found: " + commentId, "COMMENT_NOT_FOUND");
    }

    private LogGroup find(Long id) {
        return timeline.find(id);
    }

    private static ResourceNotFoundException notFound(Long id) {
        return LogGroupTimeline.notFound(id);
    }

    private Instant now() {
        return timeline.now();
    }

    private static void afterCommit(Runnable action) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            action.run();
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                action.run();
            }
        });
    }
}
