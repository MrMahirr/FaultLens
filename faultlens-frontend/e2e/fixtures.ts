import {
  test as base,
  expect,
  type Browser,
  type BrowserContext,
  type Page,
} from "@playwright/test";
import { FaultLensApi } from "./helpers/api";
import { E2E_BASE_URL } from "./helpers/env";
import { MailpitClient } from "./helpers/mailpit";

/**
 * Configures a browser context to render the UI deterministically in English so selectors match
 * `messages/en/*.json` regardless of the backend's `system_settings.language`.
 */
export async function applyEnglishLocale(context: BrowserContext): Promise<void> {
  await context.addCookies([{ name: "NEXT_LOCALE", value: "en", url: E2E_BASE_URL }]);
  await context.addInitScript(() => {
    try {
      window.localStorage.setItem("fl-locale-explicit", "1");
    } catch {
      // Ignore storage errors in restricted contexts.
    }
  });
}

/** Signs in through the real `/login` screen (writes access token in memory + HttpOnly refresh cookie). */
export async function signInViaUi(page: Page, username: string, password: string): Promise<void> {
  await page.goto("/login");
  await page.getByLabel("Username or e-mail").fill(username);
  await page.getByLabel("Password", { exact: true }).fill(password);
  await page.getByRole("button", { name: "Sign in" }).click();
}

/** Creates an isolated browser context + page configured with English locale (for multi-user tests). */
export async function openFreshPage(browser: Browser): Promise<{
  context: BrowserContext;
  page: Page;
}> {
  const context = await browser.newContext({ baseURL: E2E_BASE_URL });
  await applyEnglishLocale(context);
  const page = await context.newPage();
  return { context, page };
}

/**
 * Ensures a required stack capability (e.g. `registration_enabled`, `google_enabled`) is active.
 * Under CI (`process.env.CI`), misconfiguration FAILS the test instead of silently skipping;
 * locally, it skips with a clear reason.
 */
export function requireStackCapability(enabled: boolean, reason: string): void {
  if (process.env.CI) {
    expect(enabled, `Misconfigured E2E stack in CI: ${reason}`).toBe(true);
    return;
  }
  test.skip(!enabled, reason);
}

interface E2EFixtures {
  mailpit: MailpitClient;
  api: FaultLensApi;
}

export const test = base.extend<E2EFixtures>({
  context: async ({ context }, provide) => {
    await applyEnglishLocale(context);
    await provide(context);
  },
  mailpit: async ({ request }, provide) => {
    await provide(new MailpitClient(request));
  },
  api: async ({ request, mailpit }, provide) => {
    await provide(new FaultLensApi(request, mailpit));
  },
});

export { expect };
