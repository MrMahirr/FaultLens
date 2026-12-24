-- P11 / 17: account self-service (pending e-mail change, account deletion/anonymization,
-- passwordless password setup, and sole-member workspace soft delete).
--
--   * users.pending_email + pending_email_requested_at hold an unconfirmed e-mail change target;
--     users.email and users.email_verified_at remain untouched until the new address is confirmed.
--   * users.deleted_at marks an anonymized account (FKs from comments/events/assignments stay
--     valid while PII, credentials, identities, memberships and sessions are removed).
--   * auth_tokens allows EMAIL_CHANGE (24 h, bound_hash to pending address) and ACCOUNT_DELETE
--     (30 min, passwordless deletion confirmation).
--   * ${app_role} gains UPDATE (deleted_at) on workspaces (so sole-member workspaces are
--     soft-deleted together with the account; allow_host_sources, type and hard DELETE stay with
--     the owner) and DELETE on notification_settings (to drop settings owned by a deleted account).
--
-- Rollback (manual):
--   REVOKE UPDATE (deleted_at) ON workspaces FROM ${app_role};
--   REVOKE DELETE ON notification_settings FROM ${app_role};
--   DELETE FROM auth_tokens WHERE type IN ('EMAIL_CHANGE', 'ACCOUNT_DELETE');
--   ALTER TABLE auth_tokens DROP CONSTRAINT auth_tokens_type_check;
--   ALTER TABLE auth_tokens ADD CONSTRAINT auth_tokens_type_check
--       CHECK (type IN ('EMAIL_VERIFY', 'EMAIL_CONFIRM', 'PASSWORD_RESET'));
--   ALTER TABLE users
--       DROP CONSTRAINT users_pending_email_not_blank,
--       DROP COLUMN deleted_at,
--       DROP COLUMN pending_email_requested_at,
--       DROP COLUMN pending_email;
--   DELETE FROM flyway_schema_history WHERE version = '39';

ALTER TABLE users
    ADD COLUMN pending_email              VARCHAR(255),
    ADD COLUMN pending_email_requested_at TIMESTAMPTZ,
    ADD COLUMN deleted_at                 TIMESTAMPTZ,
    ADD CONSTRAINT users_pending_email_not_blank CHECK (pending_email IS NULL OR btrim(pending_email) <> '');

ALTER TABLE auth_tokens
    DROP CONSTRAINT IF EXISTS auth_tokens_type_check;

ALTER TABLE auth_tokens
    ADD CONSTRAINT auth_tokens_type_check
        CHECK (type IN ('EMAIL_VERIFY', 'EMAIL_CONFIRM', 'EMAIL_CHANGE', 'PASSWORD_RESET', 'ACCOUNT_DELETE'));

GRANT UPDATE (deleted_at) ON workspaces TO ${app_role};
GRANT DELETE ON notification_settings TO ${app_role};
