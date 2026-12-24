package com.faultlens.api.quota;

import java.time.LocalDate;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * The notices about the daily lines that were already sent ({@code workspace_quota_notices}, V47) and
 * the people who get them. The claim is one insert that only one instance wins.
 */
@Component
@RequiredArgsConstructor
public class QuotaNoticeStore {
    /** A live owner or admin; {@code email} is null unless the address is verified. */
    record Manager(long userId, String email, String locale) {
    }

    private final JdbcTemplate jdbc;

    /** True for the one caller that made the row: only that one sends the notice. */
    boolean claim(long workspaceId, LocalDate day, int threshold) {
        return jdbc.update("""
                INSERT INTO workspace_quota_notices (workspace_id, day, threshold) VALUES (?, ?, ?)
                ON CONFLICT DO NOTHING
                """, workspaceId, day, threshold) == 1;
    }

    List<Manager> managersOf(long workspaceId) {
        return jdbc.query("""
                SELECT u.id, CASE WHEN u.email_verified_at IS NOT NULL THEN u.email END AS email, u.locale
                  FROM workspace_members wm
                  JOIN users u ON u.id = wm.user_id AND u.deleted_at IS NULL
                 WHERE wm.workspace_id = ? AND wm.role IN ('OWNER', 'ADMIN')
                 ORDER BY u.id
                """, (rs, row) -> new Manager(rs.getLong("id"), rs.getString("email"), rs.getString("locale")),
                workspaceId);
    }

    String nameOf(long workspaceId) {
        return jdbc.queryForObject("SELECT name FROM workspaces WHERE id = ?", String.class, workspaceId);
    }

    void deleteBefore(LocalDate day) {
        jdbc.update("DELETE FROM workspace_quota_notices WHERE day < ?", day);
    }
}
