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

/** The list the backend attaches to some errors (`error.details`, e.g. SOLE_OWNER's workspaces). */
export function getApiErrorDetails(error: unknown): string[] {
  const details = (error as { response?: { data?: { error?: { details?: unknown } } } })?.response
    ?.data?.error?.details;
  return Array.isArray(details) ? details.filter((d): d is string => typeof d === "string") : [];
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
