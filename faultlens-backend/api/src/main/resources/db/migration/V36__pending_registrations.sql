-- P11 / 13: pending self-registration metadata, token attempt counter and index for 48-hour
-- unverified account cleanup.
--
--   * pending_registrations holds the account type (PERSONAL / COMPANY) and workspace name chosen at
--     sign-up until e-mail verification creates the workspace and initial "Genel" project. The row is
--     deleted on verification and cascades when an unverified account is removed (lazily on touch or
--     by the cleanup job). A pending account lives exactly users.created_at + 48h; resends never
--     extend it, so no separate "last sent" timestamp is kept.
--   * Like users and auth_tokens, pending_registrations is an identity/platform table without a
--     workspace_id/project_id and carries no row-level security policy; ${app_role} gets CRUD rights.
--   * auth_tokens.failed_attempts counts wrong-password attempts against a verification token, so
--     verification has its own limiter keyed by token (it must not share the sign-in limiter, which
--     anybody could trip through /login to lock the victim out of verifying).
--   * idx_users_unverified_created_at keeps the lazy expiry and the hourly cleanup scan bounded to
--     unverified rows.
--
-- Rollback (manual; drops pending registration state, attempt counter and cleanup index):
--   REVOKE ALL ON pending_registrations FROM ${app_role};
--   DROP TABLE pending_registrations;
--   ALTER TABLE auth_tokens DROP COLUMN failed_attempts;
--   DROP INDEX idx_users_unverified_created_at;
--   DELETE FROM flyway_schema_history WHERE version = '36';

CREATE TABLE pending_registrations (
    user_id        BIGINT       PRIMARY KEY REFERENCES users(id) ON DELETE CASCADE,
    account_type   VARCHAR(16)  NOT NULL CHECK (account_type IN ('COMPANY', 'PERSONAL')),
    workspace_name VARCHAR(100) NOT NULL,
    created_at     TIMESTAMPTZ  NOT NULL DEFAULT now()
);

ALTER TABLE auth_tokens
    ADD COLUMN failed_attempts INTEGER NOT NULL DEFAULT 0;

CREATE INDEX idx_users_unverified_created_at
    ON users (created_at)
    WHERE activated_at IS NULL;

GRANT SELECT, INSERT, UPDATE, DELETE ON pending_registrations TO ${app_role};
