-- P11 / 22: limits per workspace type, and the table of the platform owners.
--
--   * The limits live in the singleton row of system_settings, one set for PERSONAL and one for
--     COMPANY workspaces: lines per day, projects, members and sources. A limit is always positive;
--     "no limit" is not a value, it is the right of a platform owner (below).
--   * platform_owners holds the users whose workspaces no quota applies to. It stays empty: the right
--     lifts every limit, so only the owner of the installation gives it, by hand, as the schema owner
--     (deploy/super-owner.sh). ${app_role} may read the table and nothing else, so no request of the
--     application and no flaw in it can hand the right out. Closing an account only marks it
--     deleted and keeps the row here, so whoever reads the right also asks for a live account.
--
-- Rollback (manual; the limits and the owners are lost):
--   DROP TABLE platform_owners;
--   ALTER TABLE system_settings
--       DROP COLUMN quota_personal_daily_lines, DROP COLUMN quota_personal_projects,
--       DROP COLUMN quota_personal_members, DROP COLUMN quota_personal_sources,
--       DROP COLUMN quota_company_daily_lines, DROP COLUMN quota_company_projects,
--       DROP COLUMN quota_company_members, DROP COLUMN quota_company_sources;
--   DELETE FROM flyway_schema_history WHERE version = '46';

ALTER TABLE system_settings
    ADD COLUMN quota_personal_daily_lines BIGINT  NOT NULL DEFAULT 100000   CHECK (quota_personal_daily_lines > 0),
    ADD COLUMN quota_personal_projects    INTEGER NOT NULL DEFAULT 3        CHECK (quota_personal_projects > 0),
    ADD COLUMN quota_personal_members     INTEGER NOT NULL DEFAULT 5        CHECK (quota_personal_members > 0),
    ADD COLUMN quota_personal_sources     INTEGER NOT NULL DEFAULT 5        CHECK (quota_personal_sources > 0),
    ADD COLUMN quota_company_daily_lines  BIGINT  NOT NULL DEFAULT 1000000  CHECK (quota_company_daily_lines > 0),
    ADD COLUMN quota_company_projects     INTEGER NOT NULL DEFAULT 20       CHECK (quota_company_projects > 0),
    ADD COLUMN quota_company_members      INTEGER NOT NULL DEFAULT 50       CHECK (quota_company_members > 0),
    ADD COLUMN quota_company_sources      INTEGER NOT NULL DEFAULT 50       CHECK (quota_company_sources > 0);

CREATE TABLE platform_owners (
    user_id    BIGINT      PRIMARY KEY REFERENCES users(id) ON DELETE CASCADE,
    granted_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    note       TEXT
);

-- Default privileges may have granted more than reading.
REVOKE ALL ON platform_owners FROM ${app_role};
GRANT SELECT ON platform_owners TO ${app_role};
