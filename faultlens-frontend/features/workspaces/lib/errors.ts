import { getApiErrorCode, getApiErrorMessage } from "@/shared/api/errors";

/** Codes of the workspace and project endpoints that have a message of their own. */
const KNOWN_CODES = [
  "SLUG_TAKEN",
  "INVALID_SLUG",
  "RESERVED_SLUG",
  "LAST_PROJECT",
  "DEFAULT_PROJECT",
  "DEFAULT_WORKSPACE_PROTECTED",
  "PERSONAL_WORKSPACE_PROTECTED",
  "CONFIRMATION_MISMATCH",
  "CONCURRENT_CHANGE",
  "EMPTY_UPDATE",
  "WORKSPACE_NOT_FOUND",
  "PROJECT_NOT_FOUND",
  "QUOTA_EXCEEDED",
] as const;

export type WorkspaceErrorCode = (typeof KNOWN_CODES)[number];

export function workspaceErrorCode(error: unknown): WorkspaceErrorCode | undefined {
  const code = getApiErrorCode(error);
  return KNOWN_CODES.find((known) => known === code);
}

export function isSlugErrorCode(
  code: WorkspaceErrorCode | undefined,
): code is "SLUG_TAKEN" | "INVALID_SLUG" | "RESERVED_SLUG" {
  return code === "SLUG_TAKEN" || code === "INVALID_SLUG" || code === "RESERVED_SLUG";
}

/**
 * A message for a failed workspace or project call: ours for a known code, else the server's,
 * else the fallback.
 */
export function workspaceErrorMessage(
  error: unknown,
  messages: Partial<Record<WorkspaceErrorCode, string>>,
  fallback: string,
): string {
  const code = workspaceErrorCode(error);
  return (code && messages[code]) || getApiErrorMessage(error, fallback);
}
