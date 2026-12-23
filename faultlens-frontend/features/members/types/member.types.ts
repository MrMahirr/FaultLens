import type { WorkspaceRole, WorkspaceType } from "@/features/workspaces/types/workspace.types";

/** What a member may hold in one project; admins and owners reach every project without a row. */
export type MemberProjectRole = "EDITOR" | "VIEWER";

/** The workspace roles a person can be given; OWNER only changes hands by a transfer. */
export type AssignableRole = "ADMIN" | "MEMBER";

export interface ProjectRoleAssignment {
  projectId: number;
  role: MemberProjectRole;
}

/** One member of a workspace (GET /workspaces/{id}/members). */
export interface WorkspaceMember {
  userId: number;
  username: string;
  email: string | null;
  /** Typed for a staff account of this workspace, not yet confirmed by its holder. */
  pendingEmail?: string | null;
  role: WorkspaceRole;
  /** The workspace made this account: it may reset the password, and removing it closes the account. */
  managed: boolean;
  mustChangePassword: boolean;
  joinedAt: string;
  projectRoles: ProjectRoleAssignment[];
}

/** Body of POST /workspaces/{id}/staff. The client chooses the temporary password. */
export interface CreateStaffInput {
  username: string;
  email?: string;
  role: AssignableRole;
  projectRoles: ProjectRoleAssignment[];
  temporaryPassword: string;
}

/** Body of PATCH /workspaces/{id}/members/{userId}: send only what changes. */
export interface UpdateMemberInput {
  role?: AssignableRole;
  projectRoles?: ProjectRoleAssignment[];
}

/** Body of POST /workspaces/{id}/members/{userId}/reset-password. */
export interface ResetMemberPasswordInput {
  temporaryPassword: string;
}

/** Body of POST /workspaces/{id}/transfer-ownership. */
export interface TransferOwnershipInput {
  userId: number;
}

/** Whether an open invitation can be used; the other two are fixed by sending it again. */
export type InvitationStatus = "PENDING" | "EXPIRED" | "INVITER_REMOVED";

/** An open invitation as the managers see it. The token is never part of it. */
export interface Invitation {
  id: number;
  email: string;
  role: WorkspaceRole;
  projectRoles: ProjectRoleAssignment[];
  locale: string | null;
  status: InvitationStatus;
  /** Username of the inviter; null when that account is gone. */
  invitedBy: string | null;
  createdAt: string;
  expiresAt: string;
}

/** Body of POST /workspaces/{id}/invitations. */
export interface CreateInvitationInput {
  email: string;
  role: AssignableRole;
  projectRoles: ProjectRoleAssignment[];
  /** Language of the mail; without it the inviter's own is used. */
  locale?: string;
}

/** Body of preview and accept: the token of the link, in the body and nowhere else. */
export interface InvitationTokenInput {
  token: string;
}

/** What the holder of a link is invited to. */
export interface InvitationPreview {
  workspaceName: string;
  workspaceType: WorkspaceType;
  inviterUsername: string;
  /** The invited address with its local part hidden, e.g. `a***@acme.com`. */
  emailMasked: string;
  role: WorkspaceRole;
  expiresAt: string;
  /** The address has an account: it signs in and accepts; otherwise the person registers. */
  accountExists: boolean;
}

/** Body of POST /invitations/register. */
export interface RegisterInvitedInput {
  token: string;
  username: string;
  password: string;
  locale?: string;
}
