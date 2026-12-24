-- P11 / 17 security review: deleting an account rewrites the ASSIGNED timeline entries that name it
-- (AccountNameScrubber). They are found by payload.assignee_user_id (V40); without this index every
-- deletion would read the whole log_group_events table. Partial: only ASSIGNED entries carry it.
--
-- Non-transactional (see .sql.conf) so the index is built CONCURRENTLY and timeline writes go on.
-- Dropped first, in case an earlier run left an invalid one behind; after an SQL error:
--   DELETE FROM flyway_schema_history WHERE version = '41' AND NOT success;
--
-- Rollback (manual): DROP INDEX CONCURRENTLY idx_log_group_events_assignee_user;
--                    DELETE FROM flyway_schema_history WHERE version = '41';

DROP INDEX CONCURRENTLY IF EXISTS idx_log_group_events_assignee_user;
CREATE INDEX CONCURRENTLY idx_log_group_events_assignee_user
    ON log_group_events (((payload->>'assignee_user_id')::bigint)) WHERE type = 'ASSIGNED';
