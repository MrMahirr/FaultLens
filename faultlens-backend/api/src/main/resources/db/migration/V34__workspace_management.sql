-- P11 / 11: workspaces and projects are managed through the API.
--
--   * A project is deleted softly: deleted_at hides it from every access check at once (ProjectAccessSql),
--     its sources, API keys and alarm rules are switched off in the same transaction, and a purge job
--     (task 23) removes the rows later. Until then the rows are only unreachable, not gone.
--   * A deleted project must not keep its address: the slug is unique among live projects only.
--   * ${app_role} may create workspaces and projects and change their name and slug, nothing else:
--     column rights, so that allow_host_sources, the workspace of a project or deleted_at of a workspace
--     stay with the owner. Workspace deletion belongs to task 23.
--
-- Rollback (manual; nothing is lost, but a soft-deleted project would return, so purge them first):
--   DROP INDEX projects_workspace_slug_live;
--   ALTER TABLE projects ADD CONSTRAINT projects_workspace_id_slug_key UNIQUE (workspace_id, slug);
--   ALTER TABLE projects DROP COLUMN deleted_at;
--   REVOKE INSERT, UPDATE ON workspaces, projects FROM ${app_role};
--   GRANT UPDATE (name) ON workspaces TO ${app_role};
--   REVOKE USAGE ON SEQUENCE workspaces_id_seq, projects_id_seq FROM ${app_role};
--   DELETE FROM flyway_schema_history WHERE version = '34';

ALTER TABLE projects ADD COLUMN deleted_at TIMESTAMPTZ;

ALTER TABLE projects DROP CONSTRAINT projects_workspace_id_slug_key;
CREATE UNIQUE INDEX projects_workspace_slug_live ON projects (workspace_id, slug) WHERE deleted_at IS NULL;

GRANT INSERT (slug, name, type), UPDATE (name, slug) ON workspaces TO ${app_role};
GRANT INSERT (workspace_id, slug, name), UPDATE (name, slug, deleted_at) ON projects TO ${app_role};
GRANT USAGE ON SEQUENCE workspaces_id_seq, projects_id_seq TO ${app_role};
