"use client";

import { useAuthStore } from "@/features/auth/store/auth.store";
import { useOptionalProject } from "@/features/workspaces/providers/ProjectProvider";
import { decodeJwt } from "@/shared/lib/jwt";

export type Role = "ADMIN" | "EDITOR" | "VIEWER";

/**
 * What a role may do; mirrors the backend's {@code Roles} / {@code @PreAuthorize} rules.
 * The UI only hides controls — the API enforces the same rules.
 */
export type Permission = "edit" | "delete" | "manageUsers" | "manageSystem" | "manageApiKeys";

const PERMISSIONS: Record<Role, ReadonlySet<Permission>> = {
  ADMIN: new Set(["edit", "delete", "manageUsers", "manageSystem", "manageApiKeys"]),
  EDITOR: new Set(["edit"]),
  VIEWER: new Set(),
};

/** Normalizes any role string into the supported UI role union; unknown → VIEWER. */
export function normalizeRole(role: string | undefined | null): Role {
  return role === "ADMIN" || role === "EDITOR" ? role : "VIEWER";
}

/**
 * The global role of the token (used outside a project context, e.g. platform settings).
 * Unknown → VIEWER.
 */
export function roleOf(token: string | null, storedRole: string | undefined): Role {
  const claim = token ? decodeJwt(token)?.roles?.[0]?.replace("ROLE_", "") : undefined;
  return normalizeRole(claim ?? storedRole);
}

export function can(role: Role, permission: Permission): boolean {
  return PERMISSIONS[role].has(permission);
}

/**
 * Effective role for the current view:
 * - inside a project (`ProjectProvider`), always the project membership role (ignores the global token role);
 * - outside a project (account/platform screens such as `/settings`), the global token role.
 */
export function useRole(): Role {
  const activeProject = useOptionalProject();
  const token = useAuthStore((state) => state.token);
  const storedRole = useAuthStore((state) => state.user?.role);
  if (activeProject) {
    return normalizeRole(activeProject.role);
  }
  return roleOf(token, storedRole);
}

/** `const canDelete = useCan("delete")` */
export function useCan(permission: Permission): boolean {
  return can(useRole(), permission);
}
