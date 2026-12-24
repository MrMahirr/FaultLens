-- P11 / 17 security re-review (N3): V40 granted UPDATE (actor, payload) on log_group_events so
-- account anonymization can scrub deleted usernames across projects (AccountNameScrubber, system
-- scope). A tenant-scoped request must never rewrite timeline history, so restrict UPDATE to
-- system scope (app.system = 'on') via a RESTRICTIVE RLS policy.
--
-- Rollback (manual):
--   DROP POLICY IF EXISTS events_update_system_only ON log_group_events;
--   DELETE FROM flyway_schema_history WHERE version = '42';

CREATE POLICY events_update_system_only ON log_group_events
    AS RESTRICTIVE FOR UPDATE TO ${app_role}
    USING ((SELECT current_setting('app.system', true)) = 'on')
    WITH CHECK ((SELECT current_setting('app.system', true)) = 'on');
