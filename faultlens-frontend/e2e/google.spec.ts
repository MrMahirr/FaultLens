import { expect, requireStackCapability, test } from "./fixtures";
import { E2E_API_URL } from "./helpers/env";

test.describe("Google OAuth2 sign-in surface", () => {
  test("shows the Google button pointing to the backend authorize URL which redirects to Google with state and PKCE", async ({
    page,
    request,
    api,
  }) => {
    const config = await api.getAuthConfig();
    requireStackCapability(
      config.google_enabled,
      "GOOGLE_CLIENT_ID / GOOGLE_CLIENT_SECRET are unset on this stack",
    );

    await page.goto("/login");
    const googleLink = page.getByRole("link", { name: "Continue with Google" });
    await expect(googleLink).toBeVisible();

    const href = await googleLink.getAttribute("href");
    expect(href).toBe(`${E2E_API_URL}/auth/oauth2/authorize/google`);

    // Request the authorize endpoint without following the redirect so CI never touches Google.
    const authorizeRes = await request.get(href!, { maxRedirects: 0 });
    expect(authorizeRes.status()).toBe(302);

    const location = authorizeRes.headers()["location"];
    expect(location).toBeTruthy();

    const googleUrl = new URL(location!);
    expect(googleUrl.origin).toBe("https://accounts.google.com");
    expect(googleUrl.pathname).toBe("/o/oauth2/v2/auth");
    expect(googleUrl.searchParams.get("response_type")).toBe("code");
    expect(googleUrl.searchParams.get("client_id")).toBeTruthy();
    expect(googleUrl.searchParams.get("redirect_uri")).toContain(
      "/api/v1/auth/oauth2/callback/google",
    );
    expect(googleUrl.searchParams.get("scope")).toContain("openid");
    expect(googleUrl.searchParams.get("state")?.length ?? 0).toBeGreaterThanOrEqual(16);
    expect(googleUrl.searchParams.get("code_challenge")).toBeTruthy();
    expect(googleUrl.searchParams.get("code_challenge_method")).toBe("S256");

    const setCookie = authorizeRes.headers()["set-cookie"] ?? "";
    expect(setCookie).toContain("fl_oauth_state=");

    // With the pending state (its cookie is kept by this request context), access_denied from Google
    // is reported as a cancelled sign-in.
    const state = googleUrl.searchParams.get("state") ?? "";
    const deniedRes = await request.get(
      `${E2E_API_URL}/auth/oauth2/callback/google?error=access_denied&state=${encodeURIComponent(state)}`,
      { maxRedirects: 0 },
    );
    expect(deniedRes.status()).toBe(302);
    expect(deniedRes.headers()["location"]).toContain("/auth/callback?error=OAUTH_CANCELLED");

    // A callback without the state of a pending sign-in is refused before its error is read.
    const unknownRes = await request.get(
      `${E2E_API_URL}/auth/oauth2/callback/google?error=access_denied&state=not-a-pending-sign-in`,
      { maxRedirects: 0 },
    );
    expect(unknownRes.status()).toBe(302);
    expect(unknownRes.headers()["location"]).toContain("/auth/callback?error=OAUTH_FAILED");
  });

  test("callback page handles cancelled, failed, and unknown error responses gracefully", async ({
    page,
  }) => {
    await page.goto("/auth/callback?error=OAUTH_CANCELLED");

    await expect(page.getByRole("heading", { name: "Google sign-in was cancelled" })).toBeVisible();
    // Error query param is scrubbed from the browser address bar.
    await expect(page).toHaveURL(/\/auth\/callback$/);
    await expect(page.getByRole("link", { name: "Try again with Google" })).toBeVisible();
    await expect(page.getByRole("link", { name: "Back to sign in" })).toHaveAttribute(
      "href",
      "/login",
    );

    await page.goto("/auth/callback?error=OAUTH_FAILED");
    await expect(
      page.getByRole("heading", { name: "Could not complete Google sign-in" }),
    ).toBeVisible();
    await expect(page.getByRole("link", { name: "Sign in with password" })).toHaveAttribute(
      "href",
      "/login",
    );

    await page.goto("/auth/callback?error=NOT_A_REAL_CODE");
    await expect(
      page.getByRole("heading", { name: "Sign-in could not be completed" }),
    ).toBeVisible();
  });
});
