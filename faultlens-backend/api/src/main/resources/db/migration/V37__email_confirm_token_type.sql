-- P11 / 14 security review: allow EMAIL_CONFIRM tokens in auth_tokens so already-activated
-- accounts can verify their e-mail address without ever colliding with sign-up EMAIL_VERIFY
-- tokens (which activate accounts and provision workspaces).
--
-- Rollback (manual):
--   DELETE FROM auth_tokens WHERE type = 'EMAIL_CONFIRM';
--   ALTER TABLE auth_tokens DROP CONSTRAINT auth_tokens_type_check;
--   ALTER TABLE auth_tokens ADD CONSTRAINT auth_tokens_type_check CHECK (type IN ('EMAIL_VERIFY', 'PASSWORD_RESET'));
--   DELETE FROM flyway_schema_history WHERE version = '37';

ALTER TABLE auth_tokens
    DROP CONSTRAINT IF EXISTS auth_tokens_type_check;

ALTER TABLE auth_tokens
    ADD CONSTRAINT auth_tokens_type_check
        CHECK (type IN ('EMAIL_VERIFY', 'EMAIL_CONFIRM', 'PASSWORD_RESET'));
