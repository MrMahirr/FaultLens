import type { ProjectLocation } from "../types/workspace.types";

const RECENT_KEY = "faultlens:recent-projects";
const MAX_RECENT = 5;

/** One list per user: nobody sees what someone else used on a shared browser. */
function keyFor(userId: string): string {
  return `${RECENT_KEY}:${userId}`;
}

function isLocation(value: unknown): value is ProjectLocation {
  const candidate = value as Partial<ProjectLocation> | null;
  return (
    typeof candidate?.workspaceSlug === "string" &&
    candidate.workspaceSlug.length > 0 &&
    typeof candidate.projectSlug === "string" &&
    candidate.projectSlug.length > 0
  );
}

/** The projects this user opened last, newest first (slugs only; access is checked on display). */
export function getRecentProjects(userId: string | null): ProjectLocation[] {
  if (typeof window === "undefined" || !userId) return [];
  try {
    const raw = window.localStorage.getItem(keyFor(userId));
    const parsed: unknown = raw ? JSON.parse(raw) : [];
    return Array.isArray(parsed) ? parsed.filter(isLocation).slice(0, MAX_RECENT) : [];
  } catch {
    return [];
  }
}

export function pushRecentProject(userId: string | null, location: ProjectLocation): void {
  if (typeof window === "undefined" || !userId) return;
  try {
    const next = [
      location,
      ...getRecentProjects(userId).filter(
        (entry) =>
          entry.workspaceSlug !== location.workspaceSlug ||
          entry.projectSlug !== location.projectSlug,
      ),
    ].slice(0, MAX_RECENT);
    window.localStorage.setItem(
      keyFor(userId),
      JSON.stringify(
        next.map(({ workspaceSlug, projectSlug }) => ({ workspaceSlug, projectSlug })),
      ),
    );
  } catch {
    // Private browsing or disabled storage: the list simply stays empty.
  }
}

/** Drops this user's list (sign-out). */
export function clearRecentProjects(userId: string | null): void {
  if (typeof window === "undefined" || !userId) return;
  try {
    window.localStorage.removeItem(keyFor(userId));
  } catch {
    // Ignore storage errors.
  }
}

/**
 * Drops every user's list on this browser. For a sign-out whose account id is unknown (the token
 * was already gone): losing a shortcut list is cheaper than leaving one behind on a shared browser.
 */
export function clearAllRecentProjects(): void {
  if (typeof window === "undefined") return;
  try {
    const storage = window.localStorage;
    for (let i = storage.length - 1; i >= 0; i--) {
      const key = storage.key(i);
      if (key?.startsWith(`${RECENT_KEY}:`)) storage.removeItem(key);
    }
  } catch {
    // Ignore storage errors.
  }
}
