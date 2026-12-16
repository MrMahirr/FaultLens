-- P11 / 17 security review: account recovery and deleted-account hardening.
--
--   * auth_tokens allows EMAIL_CHANGE_CANCEL: the one-click "this wasn't me" link of the notice sent
--     to the old address (24 h, bound to the user and the pending address like EMAIL_CHANGE).
--   * users.pending_email is stored canonical (lower case, like EmailPolicy.normalize) and is never
--     the current address; rows that break this (only possible before this check) drop the request.
--   * ${app_role} may rewrite who wrote a timeline entry (UPDATE (actor, payload) on
--     log_group_events): deleting an account replaces its former username in every row linked to it
--     by id with the anonymized one (AccountNameScrubber, system scope). Nothing else of the table
--     can be changed, and RowLevelSecurityIT pins the exact list.
--   * ASSIGNED entries name the account by id as well (payload.assignee_user_id), so a reused name
--     cannot be mistaken for a deleted assignee. Existing entries get the id of the account that had
--     the name when the entry was written (same rule as V31: an account younger than the entry
--     cannot be meant).
--   * Accounts already deleted before this version get the same rewrite as new deletions.
--
-- Rollback (manual; the rewritten names cannot be restored):
--   REVOKE UPDATE (actor, payload) ON log_group_events FROM ${app_role};
--   ALTER TABLE users DROP CONSTRAINT users_pending_email_canonical;
--   DELETE FROM auth_tokens WHERE type = 'EMAIL_CHANGE_CANCEL';
--   ALTER TABLE auth_tokens DROP CONSTRAINT auth_tokens_type_check;
--   ALTER TABLE auth_tokens ADD CONSTRAINT auth_tokens_type_check
--       CHECK (type IN ('EMAIL_VERIFY', 'EMAIL_CONFIRM', 'EMAIL_CHANGE', 'PASSWORD_RESET', 'ACCOUNT_DELETE'));
--   DELETE FROM flyway_schema_history WHERE version = '40';

ALTER TABLE auth_tokens
    DROP CONSTRAINT IF EXISTS auth_tokens_type_check;

ALTER TABLE auth_tokens
    ADD CONSTRAINT auth_tokens_type_check
        CHECK (type IN ('EMAIL_VERIFY', 'EMAIL_CONFIRM', 'EMAIL_CHANGE', 'EMAIL_CHANGE_CANCEL',
                        'PASSWORD_RESET', 'ACCOUNT_DELETE'));

UPDATE users
   SET pending_email = NULL, pending_email_requested_at = NULL
 WHERE pending_email IS NOT NULL
   AND (pending_email <> lower(pending_email) OR pending_email = lower(email));

ALTER TABLE users
    ADD CONSTRAINT users_pending_email_canonical
        CHECK (pending_email IS NULL
               OR (pending_email = lower(pending_email) AND pending_email IS DISTINCT FROM lower(email)));

GRANT UPDATE (actor, payload) ON log_group_events TO ${app_role};

UPDATE log_group_events e
   SET payload = e.payload || jsonb_build_object('assignee_user_id', u.id)
  FROM users u
 WHERE e.type = 'ASSIGNED'
   AND NOT (e.payload ? 'assignee_user_id')
   AND u.username = e.payload->>'assignee'
   AND (u.created_at IS NULL OR u.created_at <= e.created_at);

-- Accounts deleted while V39 was the latest version still have their former name in these rows.
-- Locked in fingerprint order, like the processor's upsert, so the two cannot deadlock.
WITH named AS (
    SELECT g.id, assignee.username AS assignee_name, resolver.username AS resolver_name
      FROM log_groups g
      LEFT JOIN users assignee ON assignee.id = g.assignee_user_id AND assignee.deleted_at IS NOT NULL
      LEFT JOIN users resolver ON resolver.id = g.resolved_by_user_id AND resolver.deleted_at IS NOT NULL
     WHERE assignee.id IS NOT NULL OR resolver.id IS NOT NULL
     ORDER BY g.fingerprint, g.project_id
       FOR UPDATE OF g)
UPDATE log_groups g
   SET assignee = CASE WHEN g.assignee IS NOT NULL AND named.assignee_name IS NOT NULL
                       THEN named.assignee_name ELSE g.assignee END,
       resolved_by = CASE WHEN g.resolved_by IS NOT NULL AND named.resolver_name IS NOT NULL
                          THEN named.resolver_name ELSE g.resolved_by END
  FROM named
 WHERE g.id = named.id;

UPDATE log_group_comments c SET author = u.username
  FROM users u
 WHERE u.id = c.author_user_id AND u.deleted_at IS NOT NULL AND c.author <> u.username;

UPDATE log_group_events e SET actor = u.username
  FROM users u
 WHERE u.id = e.actor_user_id AND u.deleted_at IS NOT NULL AND e.actor IS DISTINCT FROM u.username;

UPDATE log_group_events e SET payload = jsonb_set(e.payload, '{assignee}', to_jsonb(u.username))
  FROM users u
 WHERE e.type = 'ASSIGNED'
   AND u.id = (e.payload->>'assignee_user_id')::bigint
   AND u.deleted_at IS NOT NULL
   AND e.payload->>'assignee' IS DISTINCT FROM u.username;

UPDATE api_keys k SET created_by = u.username
  FROM users u
 WHERE u.id = k.created_by_user_id AND u.deleted_at IS NOT NULL AND k.created_by IS DISTINCT FROM u.username;

UPDATE alarm_rules r SET created_by = u.username
  FROM users u
 WHERE u.id = r.created_by_user_id AND u.deleted_at IS NOT NULL AND r.created_by IS DISTINCT FROM u.username;
