-- P11 / 23: workspace soft-deletion restore window and purge job indexes.
--
--   * workspaces.purge_after records when a soft-deleted workspace becomes eligible for permanent
--     deletion by WorkspacePurgeJob (set to deleted_at + faultlens.workspaces.purge-after-days on
--     soft-delete, cleared to NULL on restore). Nullable so existing callers/tests that set only
--     deleted_at remain valid; the job falls back to deleted_at + purge-after-days when NULL.
--   * Backfills existing soft-deleted workspaces (e.g. from account deletion before V49) to
--     deleted_at + 30 days.
--   * Partial indexes keep the hourly purge scans and the owner's deleted-workspaces listing cheap
--     without touching live rows.
--   * ${app_role} gains UPDATE (purge_after) on workspaces alongside its existing UPDATE (deleted_at);
--     hard DELETE on workspaces and projects stays exclusively with the schema owner (maintenance pool).
--
-- Rollback (manual; purge_after deadlines are lost):
--   REVOKE UPDATE (purge_after) ON workspaces FROM ${app_role};
--   DROP INDEX IF EXISTS idx_workspace_invitations_cleanup;
--   DROP INDEX IF EXISTS idx_projects_deleted_at;
--   DROP INDEX IF EXISTS idx_workspaces_deleted_purge_after;
--   ALTER TABLE workspaces DROP COLUMN purge_after;
--   DELETE FROM flyway_schema_history WHERE version = '49';

ALTER TABLE workspaces ADD COLUMN purge_after TIMESTAMPTZ;

UPDATE workspaces
   SET purge_after = deleted_at + INTERVAL '30 days'
 WHERE deleted_at IS NOT NULL
   AND purge_after IS NULL;

CREATE INDEX idx_workspaces_deleted_purge_after
    ON workspaces (purge_after)
 WHERE deleted_at IS NOT NULL;

CREATE INDEX idx_projects_deleted_at
    ON projects (deleted_at)
 WHERE deleted_at IS NOT NULL;

CREATE INDEX idx_workspace_invitations_cleanup
    ON workspace_invitations (expires_at, revoked_at)
 WHERE accepted_at IS NULL;

GRANT UPDATE (purge_after) ON workspaces TO ${app_role};
