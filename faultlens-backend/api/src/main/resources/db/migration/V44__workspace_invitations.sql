-- P11 / 19: invitations to a workspace by e-mail.
--
--   * One row per invitation. Only the SHA-256 of the token is stored; sending it again replaces the
--     hash, so the earlier link stops working. An invitation is open while it is neither accepted nor
--     revoked; an expired one stays open (the managers see it and may send it again) until a new
--     invitation of the address revokes it. Expiry depends on the clock and cannot be part of the
--     index, so "at most one open invitation per address and workspace" counts expired ones too.
--   * email is canonical (EmailPolicy: printable ASCII, lower case, see V38). The owner role is never
--     given by an invitation, only by a transfer.
--   * project_roles is [{"project_id": 1, "role": "EDITOR"}, ...] as the API takes it; projects that
--     are gone when the invitation is accepted are skipped, so there is nothing to reference.
--   * No invitation may hold an account or a workspace back: it goes with the workspace and with the
--     account that accepted it (it contains that person's address), and an inviter who is removed is
--     forgotten, which makes the invitation unusable.
--   * Like the membership tables it is a platform table without a row level security policy: the token
--     is looked up before a workspace is known. ${app_role} may not change the workspace, the address or
--     the roles of an invitation, hence column rights.
--
-- Rollback (manual; open invitations are lost, memberships stay):
--   DROP TABLE workspace_invitations;
--   DELETE FROM flyway_schema_history WHERE version = '44';

CREATE TABLE workspace_invitations (
    id            BIGSERIAL PRIMARY KEY,
    workspace_id  BIGINT       NOT NULL REFERENCES workspaces(id) ON DELETE CASCADE,
    email         VARCHAR(255) NOT NULL
        CONSTRAINT workspace_invitations_email_canonical
            CHECK (email ~ '^[\x21-\x7E]+$'
                   AND email = translate(email, 'ABCDEFGHIJKLMNOPQRSTUVWXYZ', 'abcdefghijklmnopqrstuvwxyz')),
    role          VARCHAR(16)  NOT NULL CHECK (role IN ('ADMIN', 'MEMBER')),
    project_roles JSONB        NOT NULL DEFAULT '[]'::jsonb CHECK (jsonb_typeof(project_roles) = 'array'),
    locale        VARCHAR(8)   CHECK (locale IN ('tr', 'en')),
    token_hash    VARCHAR(64)  NOT NULL UNIQUE,
    invited_by    BIGINT       REFERENCES users(id) ON DELETE SET NULL,
    created_at    TIMESTAMPTZ  NOT NULL DEFAULT now(),
    expires_at    TIMESTAMPTZ  NOT NULL,
    accepted_at   TIMESTAMPTZ,
    accepted_by   BIGINT       REFERENCES users(id) ON DELETE CASCADE,
    revoked_at    TIMESTAMPTZ,
    CONSTRAINT workspace_invitations_accepted_by_somebody CHECK ((accepted_at IS NULL) = (accepted_by IS NULL)),
    CONSTRAINT workspace_invitations_closed_once CHECK (accepted_at IS NULL OR revoked_at IS NULL)
);

CREATE UNIQUE INDEX idx_workspace_invitations_open
    ON workspace_invitations (workspace_id, email)
    WHERE accepted_at IS NULL AND revoked_at IS NULL;

-- For the foreign keys and the deletion of an account (the index above has open invitations only).
CREATE INDEX idx_workspace_invitations_workspace ON workspace_invitations (workspace_id);
CREATE INDEX idx_workspace_invitations_invited_by ON workspace_invitations (invited_by) WHERE invited_by IS NOT NULL;
CREATE INDEX idx_workspace_invitations_accepted_by ON workspace_invitations (accepted_by) WHERE accepted_by IS NOT NULL;

GRANT SELECT, INSERT, DELETE ON workspace_invitations TO ${app_role};
GRANT UPDATE (token_hash, invited_by, expires_at, accepted_at, accepted_by, revoked_at)
    ON workspace_invitations TO ${app_role};
GRANT USAGE ON SEQUENCE workspace_invitations_id_seq TO ${app_role};
