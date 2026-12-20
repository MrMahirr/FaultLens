import { LogSourceType } from "@/shared/types/common.types";

/** Source types that read from the machine FaultLens runs on; a workspace needs the permission. */
export const HOST_SOURCE_TYPES: readonly LogSourceType[] = [
  LogSourceType.DOCKER,
  LogSourceType.LOCAL_FILE,
  LogSourceType.KUBERNETES,
];

/** What the rules need of a workspace; missing, null or anything but `true` means not permitted. */
export interface HostSourcePermission {
  allowHostSources?: boolean | null;
}

export function isHostSourceType(type: LogSourceType): boolean {
  return HOST_SOURCE_TYPES.includes(type);
}

/** True only for an explicit `true` on a known workspace: unknown is treated as not permitted. */
export function hostSourcesAllowed(workspace: HostSourcePermission | null | undefined): boolean {
  return workspace?.allowHostSources === true;
}

/** The types the add-source wizard offers, in their given order. */
export function selectableSourceTypes<T extends LogSourceType>(
  types: readonly T[],
  hostAllowed: boolean,
): T[] {
  return hostAllowed ? [...types] : types.filter((type) => !isHostSourceType(type));
}

/** Codes the source endpoints and the collector use for a refused source (also in last_error). */
export const SOURCE_ERROR_CODES = ["SOURCE_TYPE_NOT_ALLOWED", "SSH_TARGET_NOT_ALLOWED"] as const;
export type SourceErrorCode = (typeof SOURCE_ERROR_CODES)[number];

/** The known code a text (an error body's code or the collector's last_error) carries, if any. */
export function sourceErrorCodeIn(text: string | null | undefined): SourceErrorCode | undefined {
  if (!text) return undefined;
  return SOURCE_ERROR_CODES.find((code) => text.trimStart().startsWith(code));
}

/**
 * An existing source its workspace does not let run. A known workspace and the source type alone
 * decide (an old last_error lingers until the collector runs again, so it must not outvote a
 * permission granted since). While the workspace is unknown only the collector's own word counts,
 * and only for a host type (a source changed to SSH or HTTP may still carry the old text).
 */
export function isHostSourceBlocked(
  source: { type: LogSourceType; lastError?: string | null },
  workspace: HostSourcePermission | null | undefined,
): boolean {
  if (!isHostSourceType(source.type)) return false;
  if (workspace != null) return !hostSourcesAllowed(workspace);
  return sourceErrorCodeIn(source.lastError) === "SOURCE_TYPE_NOT_ALLOWED";
}

/**
 * A source the daily log quota stopped: status ERROR and a last_error that starts with
 * "QUOTA_EXCEEDED". It ends by itself at the reset (00:00 UTC), so nothing the user does (a test,
 * a retry) helps. A lingering text on a healthy source does not count.
 */
export function isQuotaPaused(source: {
  enabled?: boolean;
  status?: string;
  health?: string;
  lastError?: string | null;
}): boolean {
  const failing = source.status === "ERROR" || source.health === "ERROR";
  return (
    source.enabled !== false &&
    failing &&
    Boolean(source.lastError?.trimStart().startsWith("QUOTA_EXCEEDED"))
  );
}
