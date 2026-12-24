import type { ProjectRoleAssignment } from "../types/member.types";

/** Whether two lists give the same role in the same projects, whatever their order. */
export function sameAccess(
  a: readonly ProjectRoleAssignment[],
  b: readonly ProjectRoleAssignment[],
): boolean {
  if (a.length !== b.length) return false;
  const roles = new Map(b.map((entry) => [entry.projectId, entry.role]));
  return a.every((entry) => roles.get(entry.projectId) === entry.role);
}

/**
 * Drops the entries of a project that was in the list (`seen`) and is not any more: it was deleted,
 * and the API would refuse the whole request as PROJECT_NOT_FOUND. An entry of a project that was
 * never in the list stays: the list may simply be older than the member's access.
 */
export function withoutVanishedProjects(
  roles: readonly ProjectRoleAssignment[],
  projects: readonly { id: number }[],
  seen: ReadonlySet<number>,
): ProjectRoleAssignment[] {
  const live = new Set(projects.map((project) => project.id));
  return roles.filter((entry) => live.has(entry.projectId) || !seen.has(entry.projectId));
}
