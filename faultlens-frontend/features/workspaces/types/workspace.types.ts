export type WorkspaceType = "COMPANY" | "PERSONAL";

export type WorkspaceRole = "OWNER" | "ADMIN" | "MEMBER";

export type ProjectRole = "ADMIN" | "EDITOR" | "VIEWER";

export interface WorkspaceProject {
  id: number;
  slug: string;
  name: string;
  role: ProjectRole;
}

export interface Workspace {
  id: number;
  slug: string;
  name: string;
  type: WorkspaceType;
  role: WorkspaceRole;
  /** The caller's own account is a staff account of this workspace: the company ends it, not they. */
  managed: boolean;
  /** Whether this workspace may collect from the host: Docker, local files and Kubernetes. */
  allowHostSources: boolean;
  projects: WorkspaceProject[];
}

/** Soft-deleted workspace the caller owned that is still within its restore window (P11 / 23). */
export interface DeletedWorkspace {
  id: number;
  slug: string;
  name: string;
  type: WorkspaceType;
  deletedAt: string;
  purgeAfter: string;
}

export interface ProjectLocation {
  workspaceSlug: string;
  projectSlug: string;
}

/** Body of POST /workspaces and POST /workspaces/{id}/projects; without a slug the name makes one. */
export interface CreateWorkspaceInput {
  name: string;
  slug?: string;
}

export type CreateProjectInput = CreateWorkspaceInput;

/** Body of PATCH /workspaces/{id} and PATCH /projects/{id}: send only what changes. */
export interface UpdateWorkspaceInput {
  name?: string;
  slug?: string;
}

export type UpdateProjectInput = UpdateWorkspaceInput;

/** One counted limit. `limit` is null without a limit; `used` is null when it cannot be read. */
export interface UsageMeter {
  used: number | null;
  limit: number | null;
}

/** GET /workspaces/{id}/usage (owners and admins): what the workspace used of its limits (P11 / 22). */
export interface WorkspaceUsage {
  unlimited: boolean;
  /** When the daily lines count starts again (an instant; shown in the viewer's time). */
  resetsAt: string;
  dailyLines: UsageMeter;
  projects: UsageMeter;
  members: UsageMeter;
  sources: UsageMeter;
}
