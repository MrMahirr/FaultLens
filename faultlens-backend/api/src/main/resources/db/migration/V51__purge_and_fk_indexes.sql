-- P11 / 23 review (M2): indexes for chunked per-project purge and composite FK RI checks.
--
--   * Non-transactional (see .sql.conf with executeInTransaction=false, matching V18 and V41;
--     Flyway runs with spring.flyway.postgresql.transactional-lock: false in application.yml), so
--     CREATE INDEX CONCURRENTLY builds every index online with only a SHARE UPDATE EXCLUSIVE lock
--     (concurrent SELECT/INSERT/UPDATE/DELETE traffic is never blocked).
--   * Each index is dropped first with DROP INDEX CONCURRENTLY IF EXISTS (matching V41), in case an
--     earlier interrupted run left an INVALID index behind (CREATE INDEX IF NOT EXISTS would
--     otherwise leave an INVALID index untouched). After an SQL error, clear the failed history row
--     before re-running migrate:
--       DELETE FROM flyway_schema_history WHERE version = '51' AND NOT success;
--   * Why these six indexes (and why the remaining tables need none):
--       1. V28 added composite FKs (project_id, workspace_id) REFERENCES projects (id, workspace_id)
--          on all nine non-partitioned tenant tables, but only created project_id-leading indexes on
--          log_groups, analyses, alarms and deployments. The other five (log_group_events,
--          log_group_comments, api_keys, alarm_rules, log_sources) had no project_id index, causing
--          full table scans both on every WorkspacePurgeJob chunk and on every FK RI check during
--          DELETE FROM projects. Indexing (project_id, workspace_id) matches the exact V28 FK column
--          order and serves per-project purge chunks, FK checks, and tenant-scoped RLS queries.
--       2. projects(workspace_id) indexes SELECT id FROM projects WHERE workspace_id = ? and the
--          FK RI check on DELETE FROM workspaces for soft-deleted projects too (unlike the partial
--          unique slug index over live rows).
--       3. log_entries (partitioned, no FK to projects per V28) is already indexed per partition by
--          V29's idx_log_entries_project (project_id, timestamp DESC, id DESC); WorkspacePurgeJob
--          deletes log_entries per project per partition rather than scanning by workspace_id.
--       4. project_members PK leads with project_id; workspace_members and workspace_quota_notices
--          PKs lead with workspace_id; workspace_invitations has idx_workspace_invitations_workspace
--          (V44); users has idx_users_managed_by_workspace (V35).
--   * Size impact: two BIGINTs per row on log_group_events (medium), log_group_comments (small),
--     and tiny tables (api_keys, alarm_rules, log_sources, projects). Zero indexes added to the
--     large partitioned log_entries tables.
--
-- Rollback (manual):
--   DROP INDEX CONCURRENTLY IF EXISTS idx_projects_workspace_id;
--   DROP INDEX CONCURRENTLY IF EXISTS idx_log_sources_project_workspace;
--   DROP INDEX CONCURRENTLY IF EXISTS idx_alarm_rules_project_workspace;
--   DROP INDEX CONCURRENTLY IF EXISTS idx_api_keys_project_workspace;
--   DROP INDEX CONCURRENTLY IF EXISTS idx_log_group_comments_project_workspace;
--   DROP INDEX CONCURRENTLY IF EXISTS idx_log_group_events_project_workspace;
--   DELETE FROM flyway_schema_history WHERE version = '51';

DROP INDEX CONCURRENTLY IF EXISTS idx_log_group_events_project_workspace;
CREATE INDEX CONCURRENTLY IF NOT EXISTS idx_log_group_events_project_workspace
    ON log_group_events (project_id, workspace_id);

DROP INDEX CONCURRENTLY IF EXISTS idx_log_group_comments_project_workspace;
CREATE INDEX CONCURRENTLY IF NOT EXISTS idx_log_group_comments_project_workspace
    ON log_group_comments (project_id, workspace_id);

DROP INDEX CONCURRENTLY IF EXISTS idx_api_keys_project_workspace;
CREATE INDEX CONCURRENTLY IF NOT EXISTS idx_api_keys_project_workspace
    ON api_keys (project_id, workspace_id);

DROP INDEX CONCURRENTLY IF EXISTS idx_alarm_rules_project_workspace;
CREATE INDEX CONCURRENTLY IF NOT EXISTS idx_alarm_rules_project_workspace
    ON alarm_rules (project_id, workspace_id);

DROP INDEX CONCURRENTLY IF EXISTS idx_log_sources_project_workspace;
CREATE INDEX CONCURRENTLY IF NOT EXISTS idx_log_sources_project_workspace
    ON log_sources (project_id, workspace_id);

DROP INDEX CONCURRENTLY IF EXISTS idx_projects_workspace_id;
CREATE INDEX CONCURRENTLY IF NOT EXISTS idx_projects_workspace_id
    ON projects (workspace_id);
