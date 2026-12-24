package com.faultlens.api.service;

import com.faultlens.api.dto.LogGroupDtos.LogGroupEventDto;
import com.faultlens.api.model.LogGroupEventType;
import com.faultlens.api.security.Actor;
import com.faultlens.common.enums.GroupStatus;
import com.faultlens.common.exception.ResourceNotFoundException;
import com.faultlens.common.tenant.TenantContext;
import com.faultlens.processor.model.LogGroup;
import com.faultlens.processor.repository.LogGroupRepository;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * What the API services share about a log group (P10 / 2.1–2.2, ADR 0004): finding it, the
 * clock, and writing/reading its timeline ({@code log_group_events}). The payload keys written
 * here and read back by {@link #read} are defined once, in this class. (The processor's
 * LogGroupingService writes CREATED / REGRESSED / UNIGNORED with the same keys.)
 */
@Component
public class LogGroupTimeline {
    static final int LIMIT = 200;

    /** Takes workspace and project from the group's row, so an entry can never be in another one. */
    private static final String INSERT = """
            INSERT INTO log_group_events
                   (workspace_id, project_id, group_id, type, actor, actor_user_id, payload, created_at)
            SELECT g.workspace_id, g.project_id, g.id, ?::text, ?::text, ?::bigint,
                   jsonb_strip_nulls(jsonb_build_object(
                    'from_status', ?::text, 'ignore_until', ?::timestamptz,
                    'assignee', ?::text, 'assignee_user_id', ?::bigint, 'related_group_id', ?::bigint)), ?::timestamptz
              FROM log_groups g
             WHERE g.id = ? AND g.project_id = ?
            """;
    /**
     * Actor and assignee under their current name while the account is live, {@code null} with
     * {@code *_deleted} once it was deleted (whatever name is stored), otherwise as stored. ASSIGNED
     * entries written before V40 name the assignee only if V40 could link the name to an account.
     */
    private static final String READ = """
            SELECT e.id, e.type,
                   CASE WHEN u.deleted_at IS NOT NULL THEN NULL ELSE COALESCE(u.username, e.actor) END AS actor,
                   COALESCE(u.deleted_at IS NOT NULL, FALSE) AS actor_deleted,
                   payload->>'from_status' AS from_status,
                   (payload->>'ignore_until')::timestamptz AS ignore_until,
                   (payload->>'regression_count')::int AS regression_count,
                   CASE WHEN a.deleted_at IS NOT NULL THEN NULL
                        ELSE COALESCE(a.username, payload->>'assignee') END AS assignee,
                   COALESCE(a.deleted_at IS NOT NULL, FALSE) AS assignee_deleted,
                   (payload->>'related_group_id')::bigint AS related_group_id, e.created_at
              FROM log_group_events e
              LEFT JOIN users u ON u.id = e.actor_user_id
              LEFT JOIN users a ON a.id = (e.payload->>'assignee_user_id')::bigint
             WHERE e.group_id = ? AND e.project_id = ?
             ORDER BY e.created_at DESC, e.id DESC
             LIMIT ?
            """;

    /**
     * Optional payload of a timeline entry; null fields are not stored. An assignee is stored by name
     * and account id, so a deleted assignee is recognised even after somebody else takes the name.
     */
    public record Details(GroupStatus fromStatus, Instant ignoreUntil, String assignee, Long assigneeUserId,
                          Long relatedGroupId) {
        public static final Details NONE = new Details(null, null, null, null, null);

        public static Details fromStatus(GroupStatus from, Instant ignoreUntil) {
            return new Details(from, ignoreUntil, null, null, null);
        }

        public static Details assignee(String assignee, Long assigneeUserId) {
            return new Details(null, null, assignee, assigneeUserId, null);
        }

        public static Details related(Long groupId) {
            return new Details(null, null, null, null, groupId);
        }
    }

    private final LogGroupRepository groups;
    private final JdbcTemplate jdbc;
    private final Clock clock;

    @Autowired
    public LogGroupTimeline(LogGroupRepository groups, JdbcTemplate jdbc) {
        this(groups, jdbc, Clock.systemUTC());
    }

    LogGroupTimeline(LogGroupRepository groups, JdbcTemplate jdbc, Clock clock) {
        this.groups = groups;
        this.jdbc = jdbc;
        this.clock = clock;
    }

    /** The group of the current project, or 404 GROUP_NOT_FOUND (also for one of another project). */
    public LogGroup find(Long id) {
        return groups.findByIdAndProjectId(id, TenantContext.requireProjectId()).orElseThrow(() -> notFound(id));
    }

    public static ResourceNotFoundException notFound(Long id) {
        return new ResourceNotFoundException("Log group not found: " + id, "GROUP_NOT_FOUND");
    }

    /** Now, truncated to microseconds like timestamptz, so responses equal later reads. */
    public Instant now() {
        return clock.instant().truncatedTo(ChronoUnit.MICROS);
    }

    /** Adds an entry to a group of the current project. */
    public void write(Long groupId, LogGroupEventType type, Actor actor, Details details, Instant at) {
        jdbc.update(INSERT, type.name(), actor.name(), actor.userId(),
                details.fromStatus() == null ? null : details.fromStatus().name(),
                details.ignoreUntil() == null ? null : Timestamp.from(details.ignoreUntil()),
                details.assignee(), details.assigneeUserId(), details.relatedGroupId(), Timestamp.from(at),
                groupId, TenantContext.requireProjectId());
    }

    /** The newest {@value #LIMIT} entries, newest first (404 if the group does not exist). */
    public List<LogGroupEventDto> read(Long groupId) {
        find(groupId);
        return jdbc.query(READ, (rs, row) -> {
            Timestamp ignoreUntil = rs.getTimestamp("ignore_until");
            String fromStatus = rs.getString("from_status");
            return new LogGroupEventDto(
                    rs.getLong("id"),
                    LogGroupEventType.valueOf(rs.getString("type")),
                    rs.getString("actor"),
                    rs.getBoolean("actor_deleted"),
                    fromStatus == null ? null : GroupStatus.valueOf(fromStatus),
                    ignoreUntil == null ? null : ignoreUntil.toInstant(),
                    (Integer) rs.getObject("regression_count"),
                    rs.getString("assignee"),
                    rs.getBoolean("assignee_deleted"),
                    (Long) rs.getObject("related_group_id"),
                    rs.getTimestamp("created_at").toInstant());
        }, groupId, TenantContext.requireProjectId(), LIMIT);
    }
}
