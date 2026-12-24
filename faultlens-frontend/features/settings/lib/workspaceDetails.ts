import { getApiErrorDetailEntries, getApiErrorWorkspaces } from "@/shared/api/errors";

export interface BlockingWorkspace {
  /** Stable React key. */
  key: string;
  name: string;
  slug: string | null;
  /** Workspace settings address (where ownership / member settings live). */
  settingsHref: string | null;
}

const WORKSPACE_DETAIL_RE = /^(.+?)\s+\(([^()]+)\)$/;

/** A bare slug, as `error.details` carries since the backend lists slugs only. */
const SLUG_RE = /^[a-z0-9][a-z0-9-]*$/;

function toWorkspace(name: string, slug: string | null): BlockingWorkspace {
  return {
    key: slug ?? name,
    name,
    slug,
    settingsHref: slug ? `/w/${encodeURIComponent(slug)}/settings` : null,
  };
}

/**
 * Parses one `error.details` entry of OWNERSHIP_TRANSFER_REQUIRED.
 * Entries are `{ slug, name }` objects, bare slugs (current `details`) or legacy `"<name> (<slug>)"` strings.
 */
export function parseBlockingWorkspace(entry: unknown): BlockingWorkspace | null {
  if (typeof entry === "string") {
    const trimmed = entry.trim();
    if (trimmed === "") return null;
    const match = WORKSPACE_DETAIL_RE.exec(trimmed);
    if (match) return toWorkspace(match[1].trim(), match[2].trim());
    return SLUG_RE.test(trimmed) ? toWorkspace(trimmed, trimmed) : toWorkspace(trimmed, null);
  }
  if (entry && typeof entry === "object") {
    const { slug, name } = entry as { slug?: unknown; name?: unknown };
    const slugText = typeof slug === "string" && slug.trim() !== "" ? slug.trim() : null;
    const nameText = typeof name === "string" && name.trim() !== "" ? name.trim() : slugText;
    return nameText ? toWorkspace(nameText, slugText) : null;
  }
  return null;
}

function toWorkspaces(entries: unknown[]): BlockingWorkspace[] {
  return entries.map(parseBlockingWorkspace).filter((ws): ws is BlockingWorkspace => ws !== null);
}

/**
 * The workspaces blocking an account deletion, read from an API error: `error.workspaces`
 * (`{ slug, name }`, OWNERSHIP_TRANSFER_REQUIRED), else the entries of `error.details` (slugs only,
 * or legacy strings).
 */
export function getBlockingWorkspaces(error: unknown): BlockingWorkspace[] {
  const withNames = toWorkspaces(getApiErrorWorkspaces(error));
  return withNames.length > 0 ? withNames : toWorkspaces(getApiErrorDetailEntries(error));
}
