-- P11 / 14 security re-review.
--
-- 1. E-mail addresses are ASCII-only and stored trimmed and lower-cased (EmailPolicy). Existing
--    addresses made only of ASCII characters are normalized here. Letters are mapped with
--    translate() rather than lower(): lower() follows the database locale (under a Turkish locale
--    'I' becomes a dotless i). V35's unique index on lower(email) already guarantees that two
--    rows differing only by case cannot exist, so this cannot collide. Addresses containing
--    non-ASCII characters are left untouched (they can no longer be entered or re-entered).
--
-- 2. EMAIL_CONFIRM tokens are bound to the address they were sent to: bound_hash holds a keyed
--    hash of the normalized address, compared with the account's current address when the link is
--    used, so a link mailed to an earlier address cannot verify a later one. NULL for the other
--    token types (and for confirmation links issued before this migration, which are refused).
--
-- Rollback (manual):
--   ALTER TABLE auth_tokens DROP COLUMN bound_hash;
--   DELETE FROM flyway_schema_history WHERE version = '38';
--   (the e-mail normalization is not reversed)

UPDATE users
   SET email = translate(btrim(email), 'ABCDEFGHIJKLMNOPQRSTUVWXYZ', 'abcdefghijklmnopqrstuvwxyz')
 WHERE email IS NOT NULL
   AND email ~ '^[\x21-\x7E]+$'
   AND email <> translate(btrim(email), 'ABCDEFGHIJKLMNOPQRSTUVWXYZ', 'abcdefghijklmnopqrstuvwxyz');

ALTER TABLE auth_tokens
    ADD COLUMN bound_hash VARCHAR(64);
