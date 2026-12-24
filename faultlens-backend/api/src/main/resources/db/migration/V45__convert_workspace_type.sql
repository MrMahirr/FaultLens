-- P11 / 20: the owner of a personal workspace may turn it into a company workspace
-- (POST /workspaces/{id}/convert-to-company), once and never back.
--
--   * ${app_role} may change the type column of workspaces and nothing more than before: the
--     other columns (allow_host_sources, deleted_at) keep their own column rights. The service only
--     ever writes PERSONAL -> COMPANY, under the workspace row lock, and the CHECK constraint of V27
--     keeps the value valid.
--
-- Rollback (manual; a converted workspace keeps its type):
--   REVOKE UPDATE (type) ON workspaces FROM ${app_role};
--   DELETE FROM flyway_schema_history WHERE version = '45';

GRANT UPDATE (type) ON workspaces TO ${app_role};
