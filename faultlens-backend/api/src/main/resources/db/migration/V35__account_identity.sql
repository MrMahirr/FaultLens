-- P11 / 12: account identity schema for username-or-email sign-in, external identities and
-- one-time auth tokens.
--
--   * Blank emails become NULL so multiple accounts without an email never collide.
--   * Case-insensitive unique indexes on lower(username) and lower(email) guarantee that every
--     login identifier resolves to at most one account. If existing data has case-insensitive
--     duplicates (within usernames, within emails, or across lower(username) = lower(email) of
--     two different accounts), the migration stops before modifying anything and lists them.
--   * Existing users stay active (activated_at = created_at, falling back to now() when NULL),
--     keep email_verified_at NULL, and are marked managed_by_workspace_id = 1 unless they are
--     platform administrators or owners of a workspace.
--   * user_identities and auth_tokens are platform/identity tables (no workspace_id/project_id),
--     so like users they have no row level security policy and are granted to ${app_role}.
--
-- Rollback (manual; drops the new identity tables and columns):
--   REVOKE ALL ON user_identities, auth_tokens FROM ${app_role};
--   REVOKE USAGE ON SEQUENCE user_identities_id_seq, auth_tokens_id_seq FROM ${app_role};
--   DROP TABLE auth_tokens;
--   DROP TABLE user_identities;
--   DROP INDEX idx_users_managed_by_workspace;
--   DROP INDEX idx_users_email_lower;
--   DROP INDEX idx_users_username_lower;
--   ALTER TABLE users
--       DROP CONSTRAINT users_email_not_blank,
--       DROP COLUMN managed_by_workspace_id,
--       DROP COLUMN locale,
--       DROP COLUMN email_verified_at,
--       DROP COLUMN activated_at,
--       ALTER COLUMN password SET NOT NULL;
--   DELETE FROM flyway_schema_history WHERE version = '35';

UPDATE users
   SET email = NULLIF(btrim(email), '')
 WHERE email IS NOT NULL;

DO $$
DECLARE
    username_conflicts text;
    email_conflicts    text;
    cross_conflicts    text;
BEGIN
    SELECT string_agg(username, ', ' ORDER BY lower(username), id)
      INTO username_conflicts
      FROM users
     WHERE lower(username) IN (
         SELECT lower(username)
           FROM users
          GROUP BY lower(username)
         HAVING count(*) > 1
     );

    SELECT string_agg(username || ' (' || email || ')', ', ' ORDER BY lower(email), id)
      INTO email_conflicts
      FROM users
     WHERE email IS NOT NULL
       AND lower(email) IN (
           SELECT lower(email)
             FROM users
            WHERE email IS NOT NULL
            GROUP BY lower(email)
           HAVING count(*) > 1
       );

    SELECT string_agg(
               u1.username || ' (username) <-> ' || u2.username || ' (email: ' || u2.email || ')',
               ', ' ORDER BY lower(u1.username), u1.id, u2.id)
      INTO cross_conflicts
      FROM users u1
      JOIN users u2
        ON u1.id <> u2.id
       AND u2.email IS NOT NULL
       AND lower(btrim(u1.username)) = lower(u2.email);

    IF username_conflicts IS NOT NULL OR email_conflicts IS NOT NULL OR cross_conflicts IS NOT NULL THEN
        RAISE EXCEPTION 'Cannot migrate users to case-insensitive unique usernames/emails; resolve duplicates first. %',
            concat_ws('; ',
                CASE WHEN username_conflicts IS NOT NULL THEN 'Conflicting usernames: ' || username_conflicts END,
                CASE WHEN email_conflicts IS NOT NULL THEN 'Conflicting emails: ' || email_conflicts END,
                CASE WHEN cross_conflicts IS NOT NULL THEN 'Cross-column username/email conflicts: ' || cross_conflicts END);
    END IF;
END $$;

CREATE UNIQUE INDEX idx_users_username_lower ON users (lower(username));
CREATE UNIQUE INDEX idx_users_email_lower ON users (lower(email)) WHERE email IS NOT NULL;

ALTER TABLE users
    ALTER COLUMN password DROP NOT NULL,
    ADD COLUMN activated_at            TIMESTAMPTZ,
    ADD COLUMN email_verified_at       TIMESTAMPTZ,
    ADD COLUMN locale                  VARCHAR(8) NOT NULL DEFAULT 'tr' CHECK (locale IN ('tr', 'en')),
    ADD COLUMN managed_by_workspace_id BIGINT REFERENCES workspaces(id),
    ADD CONSTRAINT users_email_not_blank CHECK (email IS NULL OR btrim(email) <> '');

CREATE INDEX idx_users_managed_by_workspace
    ON users (managed_by_workspace_id)
    WHERE managed_by_workspace_id IS NOT NULL;

UPDATE users
   SET activated_at = COALESCE(created_at, now());

UPDATE users u
   SET managed_by_workspace_id = 1
 WHERE u.platform_admin = FALSE
   AND NOT EXISTS (
       SELECT 1
         FROM workspace_members wm
         JOIN workspaces w ON w.id = wm.workspace_id AND w.deleted_at IS NULL
        WHERE wm.user_id = u.id
          AND wm.role = 'OWNER'
   );

CREATE TABLE user_identities (
    id         BIGSERIAL PRIMARY KEY,
    user_id    BIGINT       NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    provider   VARCHAR(32)  NOT NULL,
    subject    VARCHAR(255) NOT NULL,
    email      VARCHAR(255),
    created_at TIMESTAMPTZ  NOT NULL DEFAULT now(),
    UNIQUE (provider, subject),
    UNIQUE (user_id, provider)
);

CREATE TABLE auth_tokens (
    id         BIGSERIAL PRIMARY KEY,
    user_id    BIGINT      NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    type       VARCHAR(32) NOT NULL CHECK (type IN ('EMAIL_VERIFY', 'PASSWORD_RESET')),
    token_hash VARCHAR(64) NOT NULL UNIQUE,
    expires_at TIMESTAMPTZ NOT NULL,
    used_at    TIMESTAMPTZ
);

CREATE INDEX idx_auth_tokens_user_type
    ON auth_tokens (user_id, type)
    WHERE used_at IS NULL;

GRANT SELECT, INSERT, UPDATE, DELETE ON user_identities, auth_tokens TO ${app_role};
GRANT USAGE ON SEQUENCE user_identities_id_seq, auth_tokens_id_seq TO ${app_role};
