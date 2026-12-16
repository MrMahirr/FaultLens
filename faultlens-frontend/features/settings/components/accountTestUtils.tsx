import { http, HttpResponse } from "msw";
import { API, ok } from "@/test/msw/server";
import type { ProfileResponse } from "@/features/auth/api/authApi";

/** A signed-in password account (snake_case wire shape of `GET /auth/profile`). */
export function profileWire(overrides: Record<string, unknown> = {}) {
  return {
    username: "ayse",
    email: "ayse@example.com",
    role: "VIEWER",
    email_verified: true,
    locale: "tr",
    has_password: true,
    email_pending: null,
    ...overrides,
  };
}

export function profileHandler(overrides: Record<string, unknown> = {}) {
  return http.get(`${API}/auth/profile`, () => HttpResponse.json(ok(profileWire(overrides))));
}

/** The same account as the camelCase object the cards receive as `profile`. */
export function profileProp(overrides: Partial<ProfileResponse> = {}): ProfileResponse {
  return {
    username: "ayse",
    email: "ayse@example.com",
    role: "VIEWER",
    emailVerified: true,
    locale: "tr",
    hasPassword: true,
    emailPending: null,
    ...overrides,
  };
}

export function identitiesHandler(
  identities: { provider: string; email: string | null; created_at?: string }[] = [],
  hasPassword = true,
) {
  return http.get(`${API}/account/identities`, () =>
    HttpResponse.json(
      ok({
        identities: identities.map((i) => ({ created_at: "2026-12-01T10:00:00Z", ...i })),
        has_password: hasPassword,
      }),
    ),
  );
}

export function authConfigHandler(googleEnabled: boolean) {
  return http.get(`${API}/auth/config`, () =>
    HttpResponse.json(
      ok({
        registration_enabled: true,
        google_enabled: googleEnabled,
        password_reset_enabled: true,
      }),
    ),
  );
}
