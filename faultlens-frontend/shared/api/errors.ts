/**
 * Extracts a user-facing message from an API error.
 *
 * The backend answers with two envelope shapes:
 * - ErrorEnvelope: `{ success: false, error: { code, message } }` (exceptions, validation)
 * - ApiResponse.error: `{ success: false, message }` (a few controllers)
 * Reading only one of them made several screens fall back to a generic text.
 */
export function getApiErrorMessage(error: unknown, fallback: string): string {
  const data = (
    error as { response?: { data?: { error?: { message?: unknown }; message?: unknown } } }
  )?.response?.data;
  const message = data?.error?.message ?? data?.message;
  return typeof message === "string" && message.trim() !== "" ? message : fallback;
}

/** Returns the backend error code (`error.code`), if any. */
export function getApiErrorCode(error: unknown): string | undefined {
  const code = (error as { response?: { data?: { error?: { code?: unknown } } } })?.response?.data
    ?.error?.code;
  return typeof code === "string" ? code : undefined;
}

/** The HTTP status of an API error response, if any. */
export function getApiErrorStatus(error: unknown): number | undefined {
  const status = (error as { response?: { status?: unknown } })?.response?.status;
  return typeof status === "number" ? status : undefined;
}

/** The list the backend attaches to some errors (`error.details`, e.g. SOLE_OWNER's workspaces). */
export function getApiErrorDetails(error: unknown): string[] {
  const details = (error as { response?: { data?: { error?: { details?: unknown } } } })?.response
    ?.data?.error?.details;
  return Array.isArray(details) ? details.filter((d): d is string => typeof d === "string") : [];
}

/** The `error.workspaces` list (`{ slug, name }`), sent only with OWNERSHIP_TRANSFER_REQUIRED. */
export function getApiErrorWorkspaces(error: unknown): unknown[] {
  const workspaces = (error as { response?: { data?: { error?: { workspaces?: unknown } } } })
    ?.response?.data?.error?.workspaces;
  return Array.isArray(workspaces) ? workspaces : [];
}

/**
 * The raw `error.details` entries: plain strings (e.g. `"Acme (acme)"`) or objects
 * (e.g. `{ slug, name }` for OWNERSHIP_TRANSFER_REQUIRED). Callers narrow each entry themselves.
 */
export function getApiErrorDetailEntries(error: unknown): unknown[] {
  const details = (error as { response?: { data?: { error?: { details?: unknown } } } })?.response
    ?.data?.error?.details;
  return Array.isArray(details) ? details : [];
}

/**
 * The free alternative the backend offers with SLUG_TAKEN (`error.suggestion`, e.g. "acme-2"),
 * so a form can offer it in one click.
 */
export function getApiErrorSuggestion(error: unknown): string | undefined {
  const suggestion = (error as { response?: { data?: { error?: { suggestion?: unknown } } } })
    ?.response?.data?.error?.suggestion;
  return typeof suggestion === "string" && suggestion !== "" ? suggestion : undefined;
}

/**
 * Reads a numeric `Retry-After` response header (in seconds) from a 429/503 API error, if present.
 */
export function getApiRetryAfterSeconds(error: unknown): number | undefined {
  const headers = (error as { response?: { headers?: Record<string, unknown> } })?.response
    ?.headers;
  if (!headers) return undefined;
  const raw =
    typeof (headers as { get?: (name: string) => unknown }).get === "function"
      ? (headers as { get: (name: string) => unknown }).get("retry-after")
      : (headers["retry-after"] ?? headers["Retry-After"]);
  if (typeof raw === "number" && Number.isFinite(raw) && raw > 0) {
    return Math.ceil(raw);
  }
  if (typeof raw === "string") {
    const trimmed = raw.trim();
    if (/^\d+$/.test(trimmed)) {
      const parsed = Number.parseInt(trimmed, 10);
      return parsed > 0 ? parsed : undefined;
    }
    const dateMs = Date.parse(trimmed);
    if (!Number.isNaN(dateMs)) {
      const diffSec = Math.ceil((dateMs - Date.now()) / 1000);
      return diffSec > 0 ? diffSec : undefined;
    }
  }
  return undefined;
}
