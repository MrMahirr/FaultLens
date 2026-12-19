import { useAuthStore } from "@/features/auth/store/auth.store";
import type { Workspace } from "@/features/workspaces/types/workspace.types";
import type { Invitation, WorkspaceMember } from "../types/member.types";

/** Domain-shaped (camelCase) fixtures for the members tests. */

export function member(overrides: Partial<WorkspaceMember> = {}): WorkspaceMember {
  return {
    userId: 2,
    username: "bora",
    email: "bora@acme.com",
    role: "MEMBER",
    managed: false,
    mustChangePassword: false,
    joinedAt: "2026-11-01T09:00:00Z",
    projectRoles: [],
    ...overrides,
  };
}

export function workspace(overrides: Partial<Workspace> = {}): Workspace {
  return {
    id: 10,
    slug: "acme",
    name: "Acme Corp",
    type: "COMPANY",
    role: "OWNER",
    managed: false,
    allowHostSources: true,
    projects: [
      { id: 101, slug: "api", name: "API Service", role: "ADMIN" },
      { id: 102, slug: "web", name: "Web App", role: "ADMIN" },
    ],
    ...overrides,
  };
}

export function invitation(overrides: Partial<Invitation> = {}): Invitation {
  return {
    id: 5,
    email: "new@acme.com",
    role: "MEMBER",
    projectRoles: [],
    locale: "tr",
    status: "PENDING",
    invitedBy: "alice",
    createdAt: "2026-12-01T09:00:00Z",
    expiresAt: "2026-12-08T09:00:00Z",
    ...overrides,
  };
}

/** Wire (snake_case) member as GET /workspaces/{id}/members returns it. */
export function memberWire(overrides: Record<string, unknown> = {}) {
  return {
    user_id: 2,
    username: "bora",
    email: "bora@acme.com",
    role: "MEMBER",
    managed: false,
    must_change_password: false,
    joined_at: "2026-11-01T09:00:00Z",
    project_roles: [],
    ...overrides,
  };
}

export function invitationWire(overrides: Record<string, unknown> = {}) {
  return {
    id: 5,
    email: "new@acme.com",
    role: "MEMBER",
    project_roles: [],
    locale: "tr",
    status: "PENDING",
    invited_by: "alice",
    created_at: "2026-12-01T09:00:00Z",
    expires_at: "2026-12-08T09:00:00Z",
    ...overrides,
  };
}

export function previewWire(overrides: Record<string, unknown> = {}) {
  return {
    workspace_name: "Acme Corp",
    workspace_type: "COMPANY",
    inviter_username: "alice",
    email_masked: "n***@acme.com",
    role: "MEMBER",
    expires_at: "2026-12-08T09:00:00Z",
    account_exists: false,
    ...overrides,
  };
}

/** An unsigned token as the API issues them: `sub` is the numeric user id. */
export function accountToken(id: number, username: string): string {
  const encode = (value: object) => Buffer.from(JSON.stringify(value)).toString("base64url");
  return `${encode({ alg: "none" })}.${encode({
    sub: String(id),
    username,
    roles: ["ROLE_ADMIN"],
    exp: 9_999_999_999,
  })}.`;
}

/** Signs in an account with a numeric id, as the API's tokens carry it. */
export function signInAccount(id: number, username: string, mustChangePassword = false) {
  useAuthStore.setState({
    token: accountToken(id, username),
    user: { username, role: "ADMIN", ...(mustChangePassword ? { mustChangePassword } : {}) },
  });
}
