package com.faultlens.api.workspace;

import com.faultlens.api.account.AuthTokenService;
import com.faultlens.api.dto.WorkspaceMemberDtos.ProjectRoleAssignment;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.ObjectMapper;

/**
 * The invitation rows (P11 / 19). Reads join the live workspace and the inviter's present membership,
 * so an {@link Invitation} says whether it counts now. Raw tokens are hashed here and go no further.
 *
 * <p>Writers hold the workspace's row lock ({@link WorkspaceCatalog#lockWorkspace}); reads made under
 * the same lock stay true until commit.
 */
@Repository
@RequiredArgsConstructor
class WorkspaceInvitations {
    private static final String INVITATIONS = """
            SELECT i.id, i.workspace_id, w.name AS workspace_name, w.type AS workspace_type, i.email, i.role,
                   i.project_roles::text AS project_roles, i.locale, u.username AS inviter,
                   manager.user_id IS NOT NULL AS inviter_manages, i.created_at, i.expires_at, i.accepted_by,
                   i.revoked_at IS NOT NULL AS revoked
              FROM workspace_invitations i
              JOIN workspaces w ON w.id = i.workspace_id AND w.deleted_at IS NULL
              LEFT JOIN users u ON u.id = i.invited_by AND u.deleted_at IS NULL
              LEFT JOIN workspace_members manager ON manager.workspace_id = i.workspace_id
                   AND manager.user_id = u.id AND manager.role IN ('OWNER', 'ADMIN')
            """;
    private static final String OPEN = " WHERE i.workspace_id = ? AND i.accepted_at IS NULL AND i.revoked_at IS NULL";

    private final JdbcTemplate jdbc;
    private final ObjectMapper objectMapper;

    /** The open invitations of the workspace, expired ones included, newest first. */
    List<Invitation> listOpen(long workspaceId) {
        return jdbc.query(INVITATIONS + OPEN + " ORDER BY i.created_at DESC, i.id DESC", this::map, workspaceId);
    }

    Optional<Invitation> findOpen(long workspaceId, long invitationId) {
        return jdbc.query(INVITATIONS + OPEN + " AND i.id = ?", this::map, workspaceId, invitationId).stream().findFirst();
    }

    Optional<Invitation> findOpenByEmail(long workspaceId, String email) {
        return jdbc.query(INVITATIONS + OPEN + " AND i.email = ?", this::map, workspaceId, email).stream().findFirst();
    }

    /** The invitation this is the latest token of, open or not; empty when its workspace is deleted. */
    Optional<Invitation> findByToken(String rawToken) {
        return jdbc.query(INVITATIONS + " WHERE i.token_hash = ?", this::map, AuthTokenService.hash(rawToken.trim()))
                .stream().findFirst();
    }

    long insert(long workspaceId, String email, WorkspaceRole role, List<ProjectRoleAssignment> projectRoles,
                String locale, String rawToken, long invitedBy, Instant expiresAt) {
        return jdbc.queryForObject("""
                INSERT INTO workspace_invitations
                       (workspace_id, email, role, project_roles, locale, token_hash, invited_by, expires_at)
                VALUES (?, ?, ?, ?::jsonb, ?, ?, ?, ?)
                RETURNING id
                """, Long.class, workspaceId, email, role.name(), objectMapper.writeValueAsString(projectRoles), locale,
                AuthTokenService.hash(rawToken), invitedBy, Timestamp.from(expiresAt));
    }

    /** Gives an open invitation a new token, which ends the old one, and a new inviter and expiry. */
    void renew(long invitationId, String rawToken, long invitedBy, Instant expiresAt) {
        jdbc.update("UPDATE workspace_invitations SET token_hash = ?, invited_by = ?, expires_at = ? WHERE id = ?",
                AuthTokenService.hash(rawToken), invitedBy, Timestamp.from(expiresAt), invitationId);
    }

    void revoke(long invitationId) {
        jdbc.update("UPDATE workspace_invitations SET revoked_at = now() WHERE id = ?", invitationId);
    }

    void markAccepted(long invitationId, long userId) {
        jdbc.update("UPDATE workspace_invitations SET accepted_at = now(), accepted_by = ? WHERE id = ?",
                userId, invitationId);
    }

    private Invitation map(ResultSet rs, int row) throws SQLException {
        return new Invitation(rs.getLong("id"), rs.getLong("workspace_id"), rs.getString("workspace_name"),
                WorkspaceType.valueOf(rs.getString("workspace_type")), rs.getString("email"),
                WorkspaceRole.valueOf(rs.getString("role")),
                List.of(objectMapper.readValue(rs.getString("project_roles"), ProjectRoleAssignment[].class)),
                rs.getString("locale"), rs.getString("inviter"), rs.getBoolean("inviter_manages"),
                rs.getTimestamp("created_at").toInstant(), rs.getTimestamp("expires_at").toInstant(),
                rs.getObject("accepted_by", Long.class), rs.getBoolean("revoked"));
    }
}
