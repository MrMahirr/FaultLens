import type { ProjectLocation } from "../types/workspace.types";

const PROJECT_PREFIX_RE = /^\/w\/([^/]+)\/p\/([^/]+)(\/.*)?$/;

/**
 * `decodeURIComponent` that never throws: a stray `%` in an address (`/w/a%/p/b`) is returned
 * as-is. No slug can contain `%`, so the project lookup then simply finds nothing (not-found screen).
 */
export function safeDecodeURIComponent(segment: string): string {
  try {
    return decodeURIComponent(segment);
  } catch {
    return segment;
  }
}

/** Builds `/w/{workspace}/p/{project}{path}` from explicit slugs. */
export function buildProjectPath(workspaceSlug: string, projectSlug: string, path: string): string {
  const normalized = path.startsWith("/") ? path : `/${path}`;
  const cleanSuffix = normalized === "/" ? "/dashboard" : normalized;
  return `/w/${encodeURIComponent(workspaceSlug)}/p/${encodeURIComponent(projectSlug)}${cleanSuffix}`;
}

/**
 * Prefixes a project-relative path with the given `/w/{workspace}/p/{project}` context.
 * Falls back to the normalized path without one (legacy routes redirect).
 */
export function projectPath(path: string, location: ProjectLocation | null): string {
  const normalized = path.startsWith("/") ? path : `/${path}`;
  if (!location) return normalized;
  return buildProjectPath(location.workspaceSlug, location.projectSlug, normalized);
}

/** Extracts workspace/project slugs and the inner section path (e.g. `/logs/12`) from a pathname. */
export function stripProjectPrefix(pathname: string): {
  workspaceSlug: string | null;
  projectSlug: string | null;
  sectionPath: string;
} {
  const match = PROJECT_PREFIX_RE.exec(pathname);
  if (!match) {
    return { workspaceSlug: null, projectSlug: null, sectionPath: pathname };
  }
  return {
    workspaceSlug: safeDecodeURIComponent(match[1]),
    projectSlug: safeDecodeURIComponent(match[2]),
    sectionPath: match[3] || "/dashboard",
  };
}

const WORKSPACE_PREFIX_RE = /^\/w\/([^/]+)(?:\/|$)/;

/** The workspace slug of any `/w/{workspace}/…` address (project pages and workspace settings). */
export function workspaceSlugFromPath(pathname: string): string | null {
  const match = WORKSPACE_PREFIX_RE.exec(pathname);
  return match ? safeDecodeURIComponent(match[1]) : null;
}
