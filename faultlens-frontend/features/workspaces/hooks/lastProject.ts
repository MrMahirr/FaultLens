import type { ProjectLocation, ProjectRole, Workspace } from "../types/workspace.types";

const LAST_PROJECT_KEY = "faultlens:last-project";

/**
 * Remembers the last opened workspace/project per browser tab (sessionStorage, never localStorage)
 * so legacy URLs (/logs/12, /dashboard, …) redirect back to the tab's active project without
 * interfering with other open tabs.
 */
export function getLastUsedProject(): ProjectLocation | null {
  if (typeof window === "undefined") return null;
  try {
    const raw = window.sessionStorage.getItem(LAST_PROJECT_KEY);
    if (!raw) return null;
    const parsed = JSON.parse(raw) as Partial<ProjectLocation> | null;
    if (
      parsed &&
      typeof parsed.workspaceSlug === "string" &&
      parsed.workspaceSlug.length > 0 &&
      typeof parsed.projectSlug === "string" &&
      parsed.projectSlug.length > 0
    ) {
      return { workspaceSlug: parsed.workspaceSlug, projectSlug: parsed.projectSlug };
    }
    return null;
  } catch {
    return null;
  }
}

export function setLastUsedProject(location: ProjectLocation): void {
  if (typeof window === "undefined") return;
  try {
    window.sessionStorage.setItem(LAST_PROJECT_KEY, JSON.stringify(location));
  } catch {
    // Private browsing or disabled storage: ignore cleanly.
  }
}

export function clearLastUsedProject(): void {
  if (typeof window === "undefined") return;
  try {
    window.sessionStorage.removeItem(LAST_PROJECT_KEY);
  } catch {
    // Ignore storage errors.
  }
}

/**
 * Finds the first accessible project across the user's workspaces, if any; with `role`, the first
 * one where the user holds that project role.
 */
export function findFirstAccessibleProject(
  workspaces: Workspace[],
  role?: ProjectRole,
): ProjectLocation | null {
  for (const workspace of workspaces) {
    const first = workspace.projects.find((project) => role === undefined || project.role === role);
    if (first) {
      return { workspaceSlug: workspace.slug, projectSlug: first.slug };
    }
  }
  return null;
}

/**
 * Picks the target project for legacy redirects: prefers the tab's last used project when the
 * user still has access to it, otherwise falls back to the first project returned by GET /workspaces.
 *
 * With `preferRole` (a page only that role can use, e.g. the API keys of an ADMIN) a project where
 * the user holds that role wins: the last used one if it qualifies, else the first that does. Only
 * when there is none does the plain rule apply, so the page still opens somewhere.
 */
export function resolveRedirectProject(
  workspaces: Workspace[],
  options?: { preferRole?: ProjectRole },
): ProjectLocation | null {
  const preferRole = options?.preferRole;
  const last = getLastUsedProject();
  const lastProject = last
    ? workspaces
        .find((w) => w.slug === last.workspaceSlug)
        ?.projects.find((p) => p.slug === last.projectSlug)
    : undefined;

  if (last && lastProject && (preferRole === undefined || lastProject.role === preferRole)) {
    return last;
  }
  if (preferRole !== undefined) {
    const preferred = findFirstAccessibleProject(workspaces, preferRole);
    if (preferred) return preferred;
  }
  return last && lastProject ? last : findFirstAccessibleProject(workspaces);
}
