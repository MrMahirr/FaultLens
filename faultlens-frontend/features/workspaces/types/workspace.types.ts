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
  projects: WorkspaceProject[];
}

export interface ProjectLocation {
  workspaceSlug: string;
  projectSlug: string;
}
