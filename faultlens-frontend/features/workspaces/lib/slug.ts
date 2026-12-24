/**
 * The slug rule of workspaces and projects. The backend (SlugPolicy.java) and the database
 * enforce the same rule; this copy only lets a form say so before the request goes out.
 */
export const SLUG_MAX_LENGTH = 40;
export const SLUG_PATTERN = /^[a-z0-9][a-z0-9-]{2,39}$/;

/** First path segments of the application: no workspace or project may be called like them. */
export const RESERVED_SLUGS: ReadonlySet<string> = new Set([
  "api",
  "w",
  "login",
  "register",
  "platform",
  "account",
  "invite",
]);

export type SlugProblem = "invalid" | "reserved";

/** Why a slug cannot be used, or null when it can. */
export function slugProblem(slug: string): SlugProblem | null {
  if (!SLUG_PATTERN.test(slug)) return "invalid";
  if (RESERVED_SLUGS.has(slug)) return "reserved";
  return null;
}

/**
 * A slug from a display name ("Ödeme Servisi" becomes "odeme-servisi"). It may still be too
 * short or reserved; the form validates it like a typed one.
 */
export function slugFromName(name: string): string {
  const plain = name
    .replaceAll("ı", "i")
    .replaceAll("İ", "I")
    .normalize("NFD")
    .replace(/\p{M}+/gu, "");
  return plain
    .toLowerCase()
    .replace(/[^a-z0-9]+/g, "-")
    .slice(0, SLUG_MAX_LENGTH)
    .replace(/^-+|-+$/g, "");
}
