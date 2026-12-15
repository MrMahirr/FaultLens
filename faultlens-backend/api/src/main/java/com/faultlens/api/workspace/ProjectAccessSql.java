package com.faultlens.api.workspace;

/**
 * The one rule who may use which project (P11 / A3), as a subquery for every statement that depends
 * on it: access checks, assignable users, alarm recipients. A copy of it could drift, and then
 * somebody would be notified about a project they cannot open.
 */
public final class ProjectAccessSql {
    /**
     * One row (user_id, workspace_id, project_id, role) per user and project they have access to.
     *
     * <p>Workspace owners and admins are ADMIN in every project of the workspace; members have the
     * role of their project membership. The workspace membership is always required, so a project
     * membership left behind by a removal grants nothing. Deleted workspaces and deleted projects have no users.
     *
     * <p>Always restrict it by project or user: PostgreSQL pulls the subquery up into the outer
     * query, so only those rows are read.
     */
    public static final String PROJECT_ACCESS = """
            (SELECT wm.user_id, p.workspace_id, p.id AS project_id,
                    CASE WHEN wm.role IN ('OWNER', 'ADMIN') THEN 'ADMIN' ELSE pm.role END AS role
               FROM projects p
               JOIN workspaces w ON w.id = p.workspace_id AND w.deleted_at IS NULL
               JOIN workspace_members wm ON wm.workspace_id = p.workspace_id
               LEFT JOIN project_members pm ON pm.project_id = p.id AND pm.user_id = wm.user_id
              WHERE p.deleted_at IS NULL AND (wm.role IN ('OWNER', 'ADMIN') OR pm.role IS NOT NULL))
            """;

    private ProjectAccessSql() {
    }
}
