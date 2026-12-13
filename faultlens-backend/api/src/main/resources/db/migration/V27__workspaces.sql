-- Keep existing installations on one shared default workspace and project.
CREATE TABLE workspaces (
    id BIGSERIAL PRIMARY KEY,
    slug VARCHAR(40) NOT NULL UNIQUE CHECK (slug ~ '^[a-z0-9][a-z0-9-]{2,39}$'),
    name VARCHAR(100) NOT NULL,
    type VARCHAR(16) NOT NULL CHECK (type IN ('COMPANY', 'PERSONAL')),
    allow_host_sources BOOLEAN NOT NULL DEFAULT FALSE,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    deleted_at TIMESTAMPTZ
);

CREATE TABLE workspace_members (
    workspace_id BIGINT NOT NULL REFERENCES workspaces(id) ON DELETE CASCADE,
    user_id BIGINT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    role VARCHAR(16) NOT NULL CHECK (role IN ('OWNER', 'ADMIN', 'MEMBER')),
    joined_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (workspace_id, user_id)
);
CREATE INDEX idx_workspace_members_user ON workspace_members (user_id);

CREATE TABLE projects (
    id BIGSERIAL PRIMARY KEY,
    workspace_id BIGINT NOT NULL REFERENCES workspaces(id) ON DELETE CASCADE,
    slug VARCHAR(40) NOT NULL CHECK (slug ~ '^[a-z0-9][a-z0-9-]{2,39}$'),
    name VARCHAR(100) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    UNIQUE (workspace_id, slug),
    UNIQUE (id, workspace_id)
);

CREATE TABLE project_members (
    project_id BIGINT NOT NULL REFERENCES projects(id) ON DELETE CASCADE,
    user_id BIGINT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    role VARCHAR(16) NOT NULL CHECK (role IN ('EDITOR', 'VIEWER')),
    PRIMARY KEY (project_id, user_id)
);
CREATE INDEX idx_project_members_user ON project_members (user_id);

ALTER TABLE users ADD COLUMN platform_admin BOOLEAN NOT NULL DEFAULT FALSE;

-- Explicit ids keep the documented default workspace and project stable for later migrations.
INSERT INTO workspaces (id, slug, name, type, allow_host_sources)
VALUES (1, 'default', 'Default', 'COMPANY', TRUE);
INSERT INTO projects (id, workspace_id, slug, name)
VALUES (1, 1, 'default', 'Default');
SELECT setval(pg_get_serial_sequence('workspaces', 'id'), 1, TRUE);
SELECT setval(pg_get_serial_sequence('projects', 'id'), 1, TRUE);

-- Preserve current global roles while translating them into initial memberships.
WITH oldest_admin AS (
    SELECT id FROM users WHERE role = 'ADMIN' ORDER BY created_at ASC NULLS LAST, id ASC LIMIT 1
)
INSERT INTO workspace_members (workspace_id, user_id, role)
SELECT 1, u.id,
       CASE WHEN u.id = (SELECT id FROM oldest_admin) THEN 'OWNER'
            WHEN u.role = 'ADMIN' THEN 'ADMIN'
            ELSE 'MEMBER' END
FROM users u;

UPDATE users SET platform_admin = TRUE WHERE role = 'ADMIN';

INSERT INTO project_members (project_id, user_id, role)
SELECT 1, id, role FROM users WHERE role IN ('EDITOR', 'VIEWER');
