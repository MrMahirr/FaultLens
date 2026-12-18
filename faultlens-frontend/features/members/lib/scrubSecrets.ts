import { isAxiosError } from "axios";

/**
 * A failed axios call keeps the request it sent (`config.data`, `request`), which for these calls
 * holds a temporary password, a new password or an invitation token. The mutation cache keeps the
 * error for minutes, so the secret is taken off before it gets there. The answer (`response`, the
 * code and the details the screens read) stays.
 */
export function scrubRequest<T>(error: T): T {
  if (isAxiosError(error)) {
    if (error.config) error.config.data = undefined;
    (error as { request?: unknown }).request = undefined;
  }
  return error;
}

/** Runs a call that carries a secret; when it fails, the error leaves without the request body. */
export async function withoutSecretsInErrors<T>(call: () => Promise<T>): Promise<T> {
  try {
    return await call();
  } catch (error) {
    throw scrubRequest(error);
  }
}
