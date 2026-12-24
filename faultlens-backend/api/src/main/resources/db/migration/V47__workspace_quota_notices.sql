-- P11 / 22: which workspaces have been told that their daily lines are running out (80 %) or used up (100 %).
--
--   * One row per workspace, UTC day and threshold. A job claims the row with INSERT .. ON CONFLICT DO
--     NOTHING and sends the notices only when it inserted it, so several instances tell the owners and
--     admins once. The next day has no row yet, so the notices start again.
--   * A platform table without a row level security policy, like the membership tables: it holds no
--     data of a project. The job deletes the rows of the past days; it never changes one.
--   * The notices go with the workspace.
--
-- Rollback (manual; the notices of today may be sent again if the table is created again):
--   DROP TABLE workspace_quota_notices;
--   DELETE FROM flyway_schema_history WHERE version = '47';

CREATE TABLE workspace_quota_notices (
    workspace_id BIGINT      NOT NULL REFERENCES workspaces(id) ON DELETE CASCADE,
    day          DATE        NOT NULL,
    threshold    SMALLINT    NOT NULL CHECK (threshold IN (80, 100)),
    sent_at      TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (workspace_id, day, threshold)
);

-- Default privileges may have granted more than the job needs.
REVOKE ALL ON workspace_quota_notices FROM ${app_role};
GRANT SELECT, INSERT, DELETE ON workspace_quota_notices TO ${app_role};
