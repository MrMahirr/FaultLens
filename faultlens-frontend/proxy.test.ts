import { NextRequest } from "next/server";
import { describe, expect, it } from "vitest";
import { hasSession, proxy } from "./proxy";

const NOW = 1_800_000_000;

function request(path: string, cookies: Record<string, string> = {}) {
  const req = new NextRequest(new URL(path, "http://localhost:3000"));
  for (const [name, value] of Object.entries(cookies)) req.cookies.set(name, value);
  return req;
}

describe("proxy session check", () => {
  it("checks the session expiry, not just the cookie's presence", () => {
    expect(hasSession(request("/dashboard", { faultlens_session: String(NOW + 60) }), NOW)).toBe(
      true,
    );
    expect(hasSession(request("/dashboard", { faultlens_session: String(NOW - 60) }), NOW)).toBe(
      false,
    );
    expect(hasSession(request("/dashboard", { faultlens_session: "1" }), NOW)).toBe(false);
    expect(hasSession(request("/dashboard", { faultlens_session: "garbage" }), NOW)).toBe(false);
    expect(hasSession(request("/dashboard"), NOW)).toBe(false);
  });

  it("ignores a legacy access-token cookie", () => {
    expect(hasSession(request("/dashboard", { faultlens_token: "a.b.c" }), NOW)).toBe(false);
  });

  it("sends visitors without a session to /login and clears stale cookies", () => {
    const response = proxy(request("/alarms", { faultlens_token: "a.b.c" }));
    expect(response.status).toBe(307);
    expect(response.headers.get("location")).toBe("http://localhost:3000/login");
    expect(response.headers.get("set-cookie")).toContain("faultlens_token=;");
  });

  it("lets a live session through and keeps it off /login", () => {
    const session = { faultlens_session: String(Math.floor(Date.now() / 1000) + 3600) };
    expect(proxy(request("/alarms", session)).headers.get("location")).toBeNull();
    expect(proxy(request("/login", session)).headers.get("location")).toBe(
      "http://localhost:3000/dashboard",
    );
  });

  it("shows the landing page to visitors and sends signed-in users to the dashboard", () => {
    expect(proxy(request("/")).headers.get("location")).toBeNull();
    const session = { faultlens_session: String(Math.floor(Date.now() / 1000) + 3600) };
    expect(proxy(request("/", session)).headers.get("location")).toBe(
      "http://localhost:3000/dashboard",
    );
  });

  it("lets an invitation link open signed out and signed in", () => {
    expect(proxy(request("/invite")).headers.get("location")).toBeNull();
    const session = { faultlens_session: String(Math.floor(Date.now() / 1000) + 3600) };
    expect(proxy(request("/invite", session)).headers.get("location")).toBeNull();
  });

  it("protects /w/[workspace]/p/[project] paths and redirects bare project roots to /dashboard", () => {
    const unauth = proxy(request("/w/acme/p/api/logs"));
    expect(unauth.status).toBe(307);
    expect(unauth.headers.get("location")).toBe("http://localhost:3000/login");

    const session = { faultlens_session: String(Math.floor(Date.now() / 1000) + 3600) };
    expect(proxy(request("/w/acme/p/api/logs", session)).headers.get("location")).toBeNull();

    const bare = proxy(request("/w/acme/p/api", session));
    expect(bare.status).toBe(307);
    expect(bare.headers.get("location")).toBe("http://localhost:3000/w/acme/p/api/dashboard");
  });

  it("keeps /register, /verify-email, /confirm-email, /forgot-password and /reset-password public and redirects signed-in users off /register", () => {
    expect(proxy(request("/register")).headers.get("location")).toBeNull();
    expect(proxy(request("/verify-email")).headers.get("location")).toBeNull();
    expect(proxy(request("/confirm-email")).headers.get("location")).toBeNull();
    expect(proxy(request("/forgot-password")).headers.get("location")).toBeNull();
    expect(proxy(request("/reset-password")).headers.get("location")).toBeNull();

    const session = { faultlens_session: String(Math.floor(Date.now() / 1000) + 3600) };
    expect(proxy(request("/register", session)).headers.get("location")).toBe(
      "http://localhost:3000/dashboard",
    );
    expect(proxy(request("/confirm-email", session)).headers.get("location")).toBeNull();
    expect(proxy(request("/reset-password", session)).headers.get("location")).toBeNull();
  });

  it("keeps the e-mail change and account deletion token pages public for everyone", () => {
    const session = { faultlens_session: String(Math.floor(Date.now() / 1000) + 3600) };
    for (const path of [
      "/confirm-email-change",
      "/cancel-email-change",
      "/confirm-account-deletion",
    ]) {
      expect(proxy(request(path)).headers.get("location")).toBeNull();
      expect(proxy(request(path, session)).headers.get("location")).toBeNull();
    }
  });

  it("returns NextResponse.next() for /auth/callback?new=1 and ?error= with and without a session marker", () => {
    const anonNew = proxy(request("/auth/callback?new=1"));
    expect(anonNew.status).toBe(200);
    expect(anonNew.headers.get("x-middleware-next")).toBe("1");
    expect(anonNew.headers.get("location")).toBeNull();

    const anonError = proxy(request("/auth/callback?error=OAUTH_CANCELLED"));
    expect(anonError.status).toBe(200);
    expect(anonError.headers.get("x-middleware-next")).toBe("1");
    expect(anonError.headers.get("location")).toBeNull();

    const session = { faultlens_session: String(Math.floor(Date.now() / 1000) + 3600) };

    const signedInNew = proxy(request("/auth/callback?new=1", session));
    expect(signedInNew.status).toBe(200);
    expect(signedInNew.headers.get("x-middleware-next")).toBe("1");
    expect(signedInNew.headers.get("location")).toBeNull();

    const signedInLinkErr = proxy(request("/auth/callback?error=IDENTITY_IN_USE", session));
    expect(signedInLinkErr.status).toBe(200);
    expect(signedInLinkErr.headers.get("x-middleware-next")).toBe("1");
    expect(signedInLinkErr.headers.get("location")).toBeNull();
  });

  it("protects /onboarding so anonymous visitors are redirected to /login", () => {
    const unauth = proxy(request("/onboarding"));
    expect(unauth.status).toBe(307);
    expect(unauth.headers.get("location")).toBe("http://localhost:3000/login");

    const session = { faultlens_session: String(Math.floor(Date.now() / 1000) + 3600) };
    expect(proxy(request("/onboarding", session)).headers.get("location")).toBeNull();
  });
});
