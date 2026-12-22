-- P11 / 22A: encrypted Slack and generic webhook URLs in notification_settings are longer than
-- their 500-character plain-text limit (AES-256-GCM 12-byte nonce + 16-byte tag + base64url +
-- enc:v1:<keyId>: prefix expands 500 bytes to ~716 characters). Widen both columns to TEXT so
-- every valid URL fits once encrypted.
--
-- Table-level grants on notification_settings to ${app_role} are unchanged.
--
-- Rollback (manual; only possible after decrypting stored values back to <= 500 chars):
--   ALTER TABLE notification_settings
--       ALTER COLUMN slack_webhook TYPE VARCHAR(500),
--       ALTER COLUMN webhook_url TYPE VARCHAR(500);
--   DELETE FROM flyway_schema_history WHERE version = '48';

ALTER TABLE notification_settings
    ALTER COLUMN slack_webhook TYPE TEXT,
    ALTER COLUMN webhook_url TYPE TEXT;
