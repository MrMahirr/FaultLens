import { getApiErrorCode, getApiErrorMessage } from "@/shared/api/errors";
import { SOURCE_ERROR_CODES, type SourceErrorCode } from "./hostSources";

/** Answered to an update or enable when someone else changed the source meanwhile (409). */
export const SOURCE_CHANGED = "SOURCE_CHANGED";

/** Answered to creating a source past the workspace's source limit (409). */
export const QUOTA_EXCEEDED = "QUOTA_EXCEEDED";

/** Every code of the source endpoints that has a text of its own. */
export type SourceMessageCode = SourceErrorCode | typeof SOURCE_CHANGED | typeof QUOTA_EXCEEDED;
const MESSAGE_CODES: readonly SourceMessageCode[] = [
  ...SOURCE_ERROR_CODES,
  SOURCE_CHANGED,
  QUOTA_EXCEEDED,
];

/** The known source error code of a failed call (read from the API body, or kept on an Error). */
export function sourceErrorCode(error: unknown): SourceMessageCode | undefined {
  const code = getApiErrorCode(error) ?? (error as { code?: unknown } | null)?.code;
  return MESSAGE_CODES.find((known) => known === code);
}

export function isSourceChanged(error: unknown): boolean {
  return sourceErrorCode(error) === SOURCE_CHANGED;
}

/** A message for a failed source call: ours for a known code, else the server's, else the fallback. */
export function sourceErrorMessage(
  error: unknown,
  messages: Record<SourceMessageCode, string>,
  fallback: string,
): string {
  const code = sourceErrorCode(error);
  return code ? messages[code] : getApiErrorMessage(error, fallback);
}
