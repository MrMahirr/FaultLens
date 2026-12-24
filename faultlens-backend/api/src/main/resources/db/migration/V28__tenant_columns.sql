-- P11 / 3: carry the default tenant on existing rows without rewriting large tables.
-- Rollback (manual):
--   DROP INDEX idx_log_groups_project_status_seen, idx_alarms_project_triggered,
--     idx_analyses_project_analyzed, idx_deployments_project_deployed;
--   ALTER TABLE log_sources DROP CONSTRAINT log_sources_project_workspace_fk;
--   ALTER TABLE log_groups DROP CONSTRAINT log_groups_project_workspace_fk;
--   ALTER TABLE log_group_comments DROP CONSTRAINT log_group_comments_project_workspace_fk;
--   ALTER TABLE log_group_events DROP CONSTRAINT log_group_events_project_workspace_fk;
--   ALTER TABLE analyses DROP CONSTRAINT analyses_project_workspace_fk;
--   ALTER TABLE alarms DROP CONSTRAINT alarms_project_workspace_fk;
--   ALTER TABLE alarm_rules DROP CONSTRAINT alarm_rules_project_workspace_fk;
--   ALTER TABLE api_keys DROP CONSTRAINT api_keys_project_workspace_fk;
--   ALTER TABLE deployments DROP CONSTRAINT deployments_project_workspace_fk;
--   ALTER TABLE log_groups DROP CONSTRAINT log_groups_project_fingerprint_key;
--   ALTER TABLE log_groups ADD CONSTRAINT log_groups_fingerprint_key UNIQUE (fingerprint);
--   ALTER TABLE log_sources DROP COLUMN workspace_id, DROP COLUMN project_id;
--   ALTER TABLE log_entries DROP COLUMN workspace_id, DROP COLUMN project_id;
--   ALTER TABLE log_groups DROP COLUMN workspace_id, DROP COLUMN project_id;
--   ALTER TABLE log_group_comments DROP COLUMN workspace_id, DROP COLUMN project_id;
--   ALTER TABLE log_group_events DROP COLUMN workspace_id, DROP COLUMN project_id;
--   ALTER TABLE analyses DROP COLUMN workspace_id, DROP COLUMN project_id;
--   ALTER TABLE alarms DROP COLUMN workspace_id, DROP COLUMN project_id;
--   ALTER TABLE alarm_rules DROP COLUMN workspace_id, DROP COLUMN project_id;
--   ALTER TABLE api_keys DROP COLUMN workspace_id, DROP COLUMN project_id;
--   ALTER TABLE deployments DROP COLUMN workspace_id, DROP COLUMN project_id;
-- Constant defaults are retained until Tasks 5-7 teach writers to supply tenant ids; Task 8 drops them.
-- log_entries intentionally has no FK: it is partitioned, and validating/scanning its partitions is
-- unnecessary here; tenant enforcement for log_entries is designed through a scoped view in ADR 0005.
ALTER TABLE log_sources ADD COLUMN workspace_id BIGINT NOT NULL DEFAULT 1, ADD COLUMN project_id BIGINT NOT NULL DEFAULT 1;
ALTER TABLE log_groups ADD COLUMN workspace_id BIGINT NOT NULL DEFAULT 1, ADD COLUMN project_id BIGINT NOT NULL DEFAULT 1;
ALTER TABLE log_group_comments ADD COLUMN workspace_id BIGINT NOT NULL DEFAULT 1, ADD COLUMN project_id BIGINT NOT NULL DEFAULT 1;
ALTER TABLE log_group_events ADD COLUMN workspace_id BIGINT NOT NULL DEFAULT 1, ADD COLUMN project_id BIGINT NOT NULL DEFAULT 1;
ALTER TABLE analyses ADD COLUMN workspace_id BIGINT NOT NULL DEFAULT 1, ADD COLUMN project_id BIGINT NOT NULL DEFAULT 1;
ALTER TABLE alarms ADD COLUMN workspace_id BIGINT NOT NULL DEFAULT 1, ADD COLUMN project_id BIGINT NOT NULL DEFAULT 1;
ALTER TABLE alarm_rules ADD COLUMN workspace_id BIGINT NOT NULL DEFAULT 1, ADD COLUMN project_id BIGINT NOT NULL DEFAULT 1;
ALTER TABLE api_keys ADD COLUMN workspace_id BIGINT NOT NULL DEFAULT 1, ADD COLUMN project_id BIGINT NOT NULL DEFAULT 1;
ALTER TABLE deployments ADD COLUMN workspace_id BIGINT NOT NULL DEFAULT 1, ADD COLUMN project_id BIGINT NOT NULL DEFAULT 1;

ALTER TABLE log_sources ADD CONSTRAINT log_sources_project_workspace_fk FOREIGN KEY (project_id, workspace_id) REFERENCES projects (id, workspace_id) NOT VALID;
ALTER TABLE log_groups ADD CONSTRAINT log_groups_project_workspace_fk FOREIGN KEY (project_id, workspace_id) REFERENCES projects (id, workspace_id) NOT VALID;
ALTER TABLE log_group_comments ADD CONSTRAINT log_group_comments_project_workspace_fk FOREIGN KEY (project_id, workspace_id) REFERENCES projects (id, workspace_id) NOT VALID;
ALTER TABLE log_group_events ADD CONSTRAINT log_group_events_project_workspace_fk FOREIGN KEY (project_id, workspace_id) REFERENCES projects (id, workspace_id) NOT VALID;
ALTER TABLE analyses ADD CONSTRAINT analyses_project_workspace_fk FOREIGN KEY (project_id, workspace_id) REFERENCES projects (id, workspace_id) NOT VALID;
ALTER TABLE alarms ADD CONSTRAINT alarms_project_workspace_fk FOREIGN KEY (project_id, workspace_id) REFERENCES projects (id, workspace_id) NOT VALID;
ALTER TABLE alarm_rules ADD CONSTRAINT alarm_rules_project_workspace_fk FOREIGN KEY (project_id, workspace_id) REFERENCES projects (id, workspace_id) NOT VALID;
ALTER TABLE api_keys ADD CONSTRAINT api_keys_project_workspace_fk FOREIGN KEY (project_id, workspace_id) REFERENCES projects (id, workspace_id) NOT VALID;
ALTER TABLE deployments ADD CONSTRAINT deployments_project_workspace_fk FOREIGN KEY (project_id, workspace_id) REFERENCES projects (id, workspace_id) NOT VALID;

ALTER TABLE log_groups DROP CONSTRAINT log_groups_fingerprint_key;
ALTER TABLE log_groups ADD CONSTRAINT log_groups_project_fingerprint_key UNIQUE (project_id, fingerprint);
CREATE INDEX idx_log_groups_project_status_seen ON log_groups (project_id, status, last_seen_at DESC);
CREATE INDEX idx_alarms_project_triggered ON alarms (project_id, triggered_at DESC);
CREATE INDEX idx_analyses_project_analyzed ON analyses (project_id, analyzed_at DESC);
CREATE INDEX idx_deployments_project_deployed ON deployments (project_id, deployed_at DESC);

-- Alter the partitioned parent last: PostgreSQL locks every partition for this metadata change.
ALTER TABLE log_entries ADD COLUMN workspace_id BIGINT NOT NULL DEFAULT 1, ADD COLUMN project_id BIGINT NOT NULL DEFAULT 1;
