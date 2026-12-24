import { randomBytes } from "node:crypto";

export const E2E_BASE_URL = (process.env.E2E_BASE_URL || "http://localhost:3000").replace(
  /\/+$/,
  "",
);

export const E2E_API_URL = (process.env.E2E_API_URL || "http://localhost:3500/api/v1").replace(
  /\/+$/,
  "",
);

export const E2E_MAILPIT_URL = (process.env.E2E_MAILPIT_URL || "http://127.0.0.1:8025").replace(
  /\/+$/,
  "",
);

/** Generates a short lowercase identifier unique across test runs (safe for usernames/slugs/emails). */
export function uniqueTag(prefix: string): string {
  const suffix = randomBytes(4).toString("hex");
  const clean = prefix.toLowerCase().replace(/[^a-z0-9]/g, "");
  return `${clean}${suffix}`;
}
