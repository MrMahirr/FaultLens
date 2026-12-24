-- P11 / 7: who did something is stored as the account's id, next to the name that is shown.
-- Names can be changed and reused, so a name must not decide who may edit a comment.
--
-- Not here: alarms (stores no user at all) and deployments (deployed_by is free text sent by the
-- client, e.g. a CI job, never an account).
--
-- Stop all old instances before this upgrade; a rolling one is not possible. They have been broken
-- since V28 (their upsert needs the dropped UNIQUE (fingerprint)), and here they would change a name
-- without its id. A leftover id next to a NULL name is ignored by the application, but a new name
-- next to the id of somebody else cannot be told from a rename.
--
-- Rollback (manual; the name columns were never changed, so nothing is lost):
--   DROP INDEX CONCURRENTLY idx_log_groups_assignee_user, idx_log_groups_resolved_by_user,
--     idx_log_group_comments_author_user, idx_log_group_events_actor_user;  -- one statement each
--   ALTER TABLE log_groups DROP COLUMN assignee_user_id, DROP COLUMN resolved_by_user_id;
--   ALTER TABLE log_group_comments DROP COLUMN author_user_id;
--   ALTER TABLE log_group_events DROP COLUMN actor_user_id;
--   ALTER TABLE alarm_rules DROP COLUMN created_by_user_id;
--   ALTER TABLE api_keys DROP COLUMN created_by_user_id;
--
-- Non-transactional (see .sql.conf): every statement commits on its own, so no lock is held while
-- the next table is filled, and the indexes can be built CONCURRENTLY. Each statement can be
-- repeated, so a run that stopped halfway can be started again:
--   * after a killed process, just start the application again;
--   * after an SQL error Flyway has recorded the version as failed and refuses to start. Remove the
--     cause, then run `flyway repair`, or without the Flyway CLI do what it does here:
--       DELETE FROM flyway_schema_history WHERE version = '31' AND NOT success;

-- 1. Columns and foreign keys. Nullable without a default: no rewrite. NOT VALID: no scan under the
--    ACCESS EXCLUSIVE lock, which is therefore only held for a moment (like V24 and V28).
ALTER TABLE log_groups
    ADD COLUMN IF NOT EXISTS assignee_user_id BIGINT,
    ADD COLUMN IF NOT EXISTS resolved_by_user_id BIGINT,
    DROP CONSTRAINT IF EXISTS log_groups_assignee_user_fk,
    DROP CONSTRAINT IF EXISTS log_groups_resolved_by_user_fk,
    ADD CONSTRAINT log_groups_assignee_user_fk
        FOREIGN KEY (assignee_user_id) REFERENCES users (id) ON DELETE SET NULL NOT VALID,
    ADD CONSTRAINT log_groups_resolved_by_user_fk
        FOREIGN KEY (resolved_by_user_id) REFERENCES users (id) ON DELETE SET NULL NOT VALID;
ALTER TABLE log_group_comments
    ADD COLUMN IF NOT EXISTS author_user_id BIGINT,
    DROP CONSTRAINT IF EXISTS log_group_comments_author_user_fk,
    ADD CONSTRAINT log_group_comments_author_user_fk
        FOREIGN KEY (author_user_id) REFERENCES users (id) ON DELETE SET NULL NOT VALID;
ALTER TABLE log_group_events
    ADD COLUMN IF NOT EXISTS actor_user_id BIGINT,
    DROP CONSTRAINT IF EXISTS log_group_events_actor_user_fk,
    ADD CONSTRAINT log_group_events_actor_user_fk
        FOREIGN KEY (actor_user_id) REFERENCES users (id) ON DELETE SET NULL NOT VALID;
ALTER TABLE alarm_rules
    ADD COLUMN IF NOT EXISTS created_by_user_id BIGINT,
    DROP CONSTRAINT IF EXISTS alarm_rules_created_by_user_fk,
    ADD CONSTRAINT alarm_rules_created_by_user_fk
        FOREIGN KEY (created_by_user_id) REFERENCES users (id) ON DELETE SET NULL NOT VALID;
ALTER TABLE api_keys
    ADD COLUMN IF NOT EXISTS created_by_user_id BIGINT,
    DROP CONSTRAINT IF EXISTS api_keys_created_by_user_fk,
    ADD CONSTRAINT api_keys_created_by_user_fk
        FOREIGN KEY (created_by_user_id) REFERENCES users (id) ON DELETE SET NULL NOT VALID;

-- 2. Existing rows, by exact user name. An account that is younger than the row cannot have written
--    it: the name was reused after its owner was deleted or renamed. Such rows stay NULL, like those
--    whose name has no account any more. Only rows with a person on them are touched.
--    Known limit: an account that is older than the row, but was renamed to a name that had become
--    free, gets the rows of the name's former owner, and with them the right to edit those comments.
--    Renames were never recorded, so this cannot be detected. Leaving every old comment without an
--    owner instead would take the rights from all authors to prevent this rare case. Where it
--    matters: UPDATE log_group_comments SET author_user_id = NULL WHERE author = '<name>'.

-- Locked in fingerprint order, like the processor's upsert, so the two cannot deadlock.
WITH named AS (
    SELECT g.id, assignee.id AS assignee_id, resolver.id AS resolver_id
      FROM log_groups g
      LEFT JOIN users assignee ON assignee.username = g.assignee
           AND (assignee.created_at IS NULL OR g.assigned_at IS NULL OR assignee.created_at <= g.assigned_at)
      LEFT JOIN users resolver ON resolver.username = g.resolved_by
           AND (resolver.created_at IS NULL OR g.resolved_at IS NULL OR resolver.created_at <= g.resolved_at)
     WHERE g.assignee IS NOT NULL OR g.resolved_by IS NOT NULL
     ORDER BY g.fingerprint
       FOR UPDATE OF g)
UPDATE log_groups g
   SET assignee_user_id = COALESCE(g.assignee_user_id, named.assignee_id),
       resolved_by_user_id = COALESCE(g.resolved_by_user_id, named.resolver_id)
  FROM named
 WHERE g.id = named.id AND (named.assignee_id IS NOT NULL OR named.resolver_id IS NOT NULL);

UPDATE log_group_comments c SET author_user_id = u.id
  FROM users u
 WHERE u.username = c.author AND c.author_user_id IS NULL
   AND (u.created_at IS NULL OR u.created_at <= c.created_at);

UPDATE log_group_events e SET actor_user_id = u.id
  FROM users u
 WHERE u.username = e.actor AND e.actor_user_id IS NULL
   AND (u.created_at IS NULL OR u.created_at <= e.created_at);

UPDATE alarm_rules r SET created_by_user_id = u.id
  FROM users u
 WHERE u.username = r.created_by AND r.created_by_user_id IS NULL
   AND (u.created_at IS NULL OR u.created_at <= r.created_at);

UPDATE api_keys k SET created_by_user_id = u.id
  FROM users u
 WHERE u.username = k.created_by AND k.created_by_user_id IS NULL
   AND (u.created_at IS NULL OR u.created_at <= k.created_at);

-- 3. Indexes: the assignee filter of the group list, and for all four ON DELETE SET NULL, which
--    otherwise scans the whole table for every deleted account. Partial: most rows have no person.
--    alarm_rules and api_keys are small and need none. Dropped first, in case an earlier run
--    left an invalid one behind.
DROP INDEX CONCURRENTLY IF EXISTS idx_log_groups_assignee_user;
CREATE INDEX CONCURRENTLY idx_log_groups_assignee_user
    ON log_groups (assignee_user_id) WHERE assignee_user_id IS NOT NULL;
DROP INDEX CONCURRENTLY IF EXISTS idx_log_groups_resolved_by_user;
CREATE INDEX CONCURRENTLY idx_log_groups_resolved_by_user
    ON log_groups (resolved_by_user_id) WHERE resolved_by_user_id IS NOT NULL;
DROP INDEX CONCURRENTLY IF EXISTS idx_log_group_comments_author_user;
CREATE INDEX CONCURRENTLY idx_log_group_comments_author_user
    ON log_group_comments (author_user_id) WHERE author_user_id IS NOT NULL;
DROP INDEX CONCURRENTLY IF EXISTS idx_log_group_events_actor_user;
CREATE INDEX CONCURRENTLY idx_log_group_events_actor_user
    ON log_group_events (actor_user_id) WHERE actor_user_id IS NOT NULL;

-- 4. Check the rows written before the constraints; reads and writes go on (like V25 and V30).
ALTER TABLE log_groups VALIDATE CONSTRAINT log_groups_assignee_user_fk;
ALTER TABLE log_groups VALIDATE CONSTRAINT log_groups_resolved_by_user_fk;
ALTER TABLE log_group_comments VALIDATE CONSTRAINT log_group_comments_author_user_fk;
ALTER TABLE log_group_events VALIDATE CONSTRAINT log_group_events_actor_user_fk;
ALTER TABLE alarm_rules VALIDATE CONSTRAINT alarm_rules_created_by_user_fk;
ALTER TABLE api_keys VALIDATE CONSTRAINT api_keys_created_by_user_fk;
