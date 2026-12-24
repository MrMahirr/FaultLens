/** Matches backend UsernamePolicy (P11 / A5). */
export const USERNAME_PATTERN = /^[a-z0-9][a-z0-9._-]{2,49}$/;

/** Matches backend UsernamePolicy.RESERVED (P11 / A5). */
export const RESERVED_USERNAMES = new Set([
  "admin",
  "root",
  "system",
  "support",
  "faultlens",
  "api-key",
]);

/** Matches backend UsernamePolicy: usernames of deleted accounts are anonymised to `deleted-<id>`. */
export const RESERVED_USERNAME_PREFIX = "deleted-";

/** True for a (lower-cased) username the backend rejects with RESERVED_USERNAME. */
export function isReservedUsername(username: string): boolean {
  return RESERVED_USERNAMES.has(username) || username.startsWith(RESERVED_USERNAME_PREFIX);
}

/** Matches backend PasswordPolicy (BCrypt 72 UTF-8 byte limit). */
export const MIN_PASSWORD_LENGTH = 8;
export const MAX_PASSWORD_BYTES = 72;

const encoder = new TextEncoder();

/** Returns the UTF-8 byte length of a string (multi-byte Turkish chars count as 2 bytes). */
export function utf8ByteLength(value: string): number {
  return encoder.encode(value).length;
}
