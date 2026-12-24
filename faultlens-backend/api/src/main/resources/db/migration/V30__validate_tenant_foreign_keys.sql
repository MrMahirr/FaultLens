-- Validate existing default-tenant rows after V28 adds columns and builds the supporting indexes.
ALTER TABLE log_sources VALIDATE CONSTRAINT log_sources_project_workspace_fk;
ALTER TABLE log_groups VALIDATE CONSTRAINT log_groups_project_workspace_fk;
ALTER TABLE log_group_comments VALIDATE CONSTRAINT log_group_comments_project_workspace_fk;
ALTER TABLE log_group_events VALIDATE CONSTRAINT log_group_events_project_workspace_fk;
ALTER TABLE analyses VALIDATE CONSTRAINT analyses_project_workspace_fk;
ALTER TABLE alarms VALIDATE CONSTRAINT alarms_project_workspace_fk;
ALTER TABLE alarm_rules VALIDATE CONSTRAINT alarm_rules_project_workspace_fk;
ALTER TABLE api_keys VALIDATE CONSTRAINT api_keys_project_workspace_fk;
ALTER TABLE deployments VALIDATE CONSTRAINT deployments_project_workspace_fk;
