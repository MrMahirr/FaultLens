-- P11 / 23 review (M1): durably record that an account ever joined a workspace via an invitation.
--
--   * DefaultWorkspaceMembership.syncAccountManagement previously relied solely on
--     EXISTS (SELECT 1 FROM workspace_invitations WHERE accepted_by = users.id) to keep invited
--     accounts unmanaged by the default workspace. Once WorkspacePurgeJob permanently deletes an
--     expired workspace and its workspace_invitations rows, that evidence disappeared, causing the
--     next platform role change to set managed_by_workspace_id = 1 (letting default-workspace
--     managers reset that personal account's password and blocking future invitations with
--     409 ACCOUNT_MANAGED).
--   * users.joined_by_invitation persists this fact on the account itself. InvitationAcceptanceService
--     sets it on acceptance and invited registration; WorkspacePurgeJob also backfills it in lock
--     order before deleting a purged workspace's invitations as defence in depth.
--   * Lock/size impact: ADD COLUMN ... BOOLEAN NOT NULL DEFAULT false is metadata-only in
--     PostgreSQL 11+ (no table rewrite, brief ACCESS EXCLUSIVE lock). The backfill updates only
--     users that accepted an invitation (driven by idx_workspace_invitations_accepted_by from V44).
--   * Grants/RLS: users already has table-level SELECT, INSERT, UPDATE, DELETE granted to
--     ${app_role} (V32) and intentionally has no RLS policy, so no grant changes are required.
--
-- Rollback (manual):
--   ALTER TABLE users DROP COLUMN IF EXISTS joined_by_invitation;
--   DELETE FROM flyway_schema_history WHERE version = '50';

ALTER TABLE users
    ADD COLUMN IF NOT EXISTS joined_by_invitation BOOLEAN NOT NULL DEFAULT false;

UPDATE users u
   SET joined_by_invitation = true
 WHERE NOT u.joined_by_invitation
   AND EXISTS (
       SELECT 1
         FROM workspace_invitations i
        WHERE i.accepted_by = u.id
   );
