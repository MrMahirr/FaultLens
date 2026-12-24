-- P11 / 8: the second lock. The application connects as a restricted role, so even a query that
-- forgets its project sees and changes the rows of no other one.
--
--   * ${app_role} gets single rights on single tables. New tables and the daily partitions of
--     log_entries get none (deliberately no ALTER DEFAULT PRIVILEGES): a migration that adds a table
--     decides about its rights and its policy itself, and RowLevelSecurityIT fails if it does not.
--   * The nine small tables of a project have row level security.
--   * log_entries is only reachable through log_entries_scoped. Row level security would keep
--     PostgreSQL from using the trigram indexes (ADR 0005).
--
-- TenantAwareDataSource sets app.workspace_id, app.project_id and app.system on every checkout. The
-- role can set them itself, so this protects against a forgotten filter, not against somebody who
-- can run SQL of their own as this role.
--
-- The schema owner keeps all rights (no FORCE): migrations, partitions and retention work on all
-- projects. Before this upgrade the role must exist and the old instances must be stopped, see
-- deploy/APP_ROLE.md. All statements only change the catalog, so the locks are short. One transaction,
-- unlike V31: there must be no moment with the rights but without the policies.
--
-- Rollback (manual, no data is lost; the old version must then connect as the owner again):
--   for each of the nine tables: DROP POLICY project_scope ON <table>;
--     ALTER TABLE <table> DISABLE ROW LEVEL SECURITY;
--   DROP VIEW log_entries_scoped;
--   DROP TRIGGER workspace_scope ON log_entries; DROP FUNCTION faultlens_refuse_other_workspace();
--   REVOKE ALL ON ALL TABLES IN SCHEMA public FROM ${app_role};
--   REVOKE ALL ON ALL SEQUENCES IN SCHEMA public FROM ${app_role};
--   REVOKE USAGE ON SCHEMA public FROM ${app_role};
--   GRANT EXECUTE ON FUNCTION faultlens_ensure_log_partitions(date, date) TO PUBLIC;
--   DELETE FROM flyway_schema_history WHERE version = '32';
-- Versions before V31 also need DEFAULT 1 back on workspace_id and project_id (see V28).

DO $$
BEGIN
    IF NOT EXISTS (SELECT FROM pg_roles WHERE rolname = '${app_role}') THEN
        RAISE EXCEPTION '${app_role} role is missing, see deploy/APP_ROLE.md';
    END IF;
    -- Usually there through PUBLIC, but not in a hardened database.
    EXECUTE format('GRANT USAGE ON SCHEMA %I TO ${app_role}', current_schema());
    IF NOT has_schema_privilege('${app_role}', current_schema(), 'USAGE') THEN
        RAISE EXCEPTION '${app_role} may not use schema %, see deploy/APP_ROLE.md', current_schema();
    END IF;
    -- A database that comes from PostgreSQL 14 or older still lets everybody create objects here.
    IF has_schema_privilege('${app_role}', current_schema(), 'CREATE') THEN
        EXECUTE format('REVOKE CREATE ON SCHEMA %I FROM PUBLIC, ${app_role}', current_schema());
        IF has_schema_privilege('${app_role}', current_schema(), 'CREATE') THEN
            RAISE EXCEPTION '${app_role} can create objects in schema %, see deploy/APP_ROLE.md', current_schema();
        END IF;
    END IF;
END $$;

-- 1. Tables of a project: writers name the project (V28 kept the default 1 until they did), and a
--    row is visible and writable only in its own project or in the system scope. Without settings
--    nullif() gives NULL, which matches nothing. Each setting is read in a subquery: once per
--    statement instead of once per row. The policy is for the application's role only; any other
--    role that is ever given rights on a table sees no rows until it gets a policy of its own.
DO $$
DECLARE
    tables CONSTANT text[] := ARRAY['log_sources', 'log_groups', 'log_group_comments', 'log_group_events',
                                    'analyses', 'alarms', 'alarm_rules', 'api_keys', 'deployments'];
    in_scope CONSTANT text := $policy$
        (SELECT current_setting('app.system', true)) = 'on'
        OR (project_id = (SELECT nullif(current_setting('app.project_id', true), '')::bigint)
            AND workspace_id = (SELECT nullif(current_setting('app.workspace_id', true), '')::bigint))
        $policy$;
    table_name text;
BEGIN
    FOREACH table_name IN ARRAY tables LOOP
        EXECUTE format('ALTER TABLE %I ALTER COLUMN workspace_id DROP DEFAULT, ALTER COLUMN project_id DROP DEFAULT, '
                       'ENABLE ROW LEVEL SECURITY', table_name);
        EXECUTE format('CREATE POLICY project_scope ON %I TO ${app_role} USING (%s) WITH CHECK (%s)',
                       table_name, in_scope, in_scope);
    END LOOP;
END $$;

GRANT SELECT, INSERT, UPDATE, DELETE ON log_sources, log_group_comments, alarms, alarm_rules TO ${app_role};
GRANT SELECT, INSERT, UPDATE ON log_groups, api_keys TO ${app_role};      -- groups: deleted by the retention
GRANT SELECT, INSERT, DELETE ON analyses TO ${app_role};
GRANT SELECT, INSERT ON log_group_events, deployments TO ${app_role};

-- 2. Log entries. The view runs with the rights of its owner, so the role needs none on the table or
--    its partitions, and WITH CHECK OPTION refuses entries of another project. There is no system
--    scope here: nothing in the application reads the entries of several projects. Only reading,
--    adding and clearing; entries are never changed.
--    The workspace counts as in the policies above, but is not compared with every row that is read:
--    no index contains it, so a count would have to read the table (frequent search, see below: p95
--    372 ms instead of 178 ms). Instead the project has to belong to the workspace of the settings,
--    checked once per statement, and the trigger at the end refuses entries with another workspace.
--    Not security_barrier: that holds back the LIKE of a search until the project is checked, and with
--    it the trigram indexes (bench/tenancy.sql, 1.7M entries a day, largest project: p95 of a rare
--    search 684 ms instead of 19 ms). It guards against functions that leak rows they should not see,
--    which needs SQL of one's own, and that could set app.project_id as well.
--    SELECT * is expanded now: a migration that adds a column to log_entries must replace the view.
CREATE VIEW log_entries_scoped AS
SELECT * FROM log_entries
 WHERE project_id = nullif(current_setting('app.project_id', true), '')::bigint
   AND EXISTS (SELECT FROM projects
                WHERE id = nullif(current_setting('app.project_id', true), '')::bigint
                  AND workspace_id = nullif(current_setting('app.workspace_id', true), '')::bigint)
WITH LOCAL CHECK OPTION;
GRANT SELECT, INSERT, DELETE ON log_entries_scoped TO ${app_role};

-- 3. Platform tables. No row level security: they are read to find out which project a request may
--    use, before there is one, and they hold no data of a project.
GRANT SELECT, INSERT, UPDATE, DELETE ON users TO ${app_role};             -- login; accounts are in several workspaces
GRANT SELECT, INSERT, UPDATE ON notification_settings TO ${app_role};     -- per account; deleted with it
GRANT SELECT, UPDATE ON system_settings TO ${app_role};                   -- one row for the installation
GRANT SELECT, INSERT, UPDATE, DELETE ON workspace_members, project_members TO ${app_role};
GRANT SELECT ON workspaces, projects TO ${app_role};
GRANT UPDATE (name) ON workspaces TO ${app_role};                         -- needed for SELECT ... FOR UPDATE
-- Nothing on flyway_schema_history.

-- 4. Ids of the tables the role inserts into. The default of log_entries.id runs with the rights of
--    the role, also through the view.
GRANT USAGE ON SEQUENCE log_sources_id_seq, log_groups_id_seq, log_group_comments_id_seq, log_group_events_id_seq,
    analyses_id_seq, alarms_id_seq, alarm_rules_id_seq, api_keys_id_seq, deployments_id_seq, log_entries_id_seq,
    users_id_seq, notification_settings_id_seq TO ${app_role};

-- 5. Creating partitions stays with the owner.
REVOKE EXECUTE ON FUNCTION faultlens_ensure_log_partitions(date, date) FROM PUBLIC;

-- Last, like in V28: this locks every partition. The default and the trigger reach all of them, the
-- trigger also those that are created later. Its condition is evaluated without calling the function.
-- It depends on the settings and not on the user, so it holds for every login that is a member of the
-- role. Without a project in the settings (the owner in maintenance or a restore) it does nothing; the
-- application gets no further then either, because the view accepts no entry. Only INSERT: nobody but
-- the owner may update entries.
CREATE FUNCTION faultlens_refuse_other_workspace() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION 'new log entry is in another workspace than the current one' USING ERRCODE = 'with_check_option_violation';
END $$;
CREATE TRIGGER workspace_scope BEFORE INSERT ON log_entries FOR EACH ROW
    WHEN (nullif(current_setting('app.project_id', true), '') IS NOT NULL
          AND NEW.workspace_id IS DISTINCT FROM nullif(current_setting('app.workspace_id', true), '')::bigint)
    EXECUTE FUNCTION faultlens_refuse_other_workspace();
ALTER TABLE log_entries ALTER COLUMN workspace_id DROP DEFAULT, ALTER COLUMN project_id DROP DEFAULT;
