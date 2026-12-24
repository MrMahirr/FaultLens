import {
  test as base,
  expect,
  type Browser,
  type BrowserContext,
  type Page,
} from "@playwright/test";
import { LOCALE_COOKIE, type Locale } from "../i18n/config";
import { MESSAGES } from "../messages";
import { UI_STORE_KEY, type ThemeId } from "../shared/lib/theme";
import { FaultLensApi } from "./helpers/api";
import { E2E_BASE_URL } from "./helpers/env";
import { MailpitClient } from "./helpers/mailpit";

/**
 * Configures a browser context to render the UI in `locale`, regardless of the backend's
 * `system_settings.language`.
 */
export async function applyLocale(context: BrowserContext, locale: Locale): Promise<void> {
  await context.addCookies([{ name: LOCALE_COOKIE, value: locale, url: E2E_BASE_URL }]);
  await context.addInitScript(() => {
    try {
      window.localStorage.setItem("fl-locale-explicit", "1");
    } catch {
      // Ignore storage errors in restricted contexts.
    }
  });
}

/** Deterministic English UI, so selectors match `messages/en/*.json`. */
export async function applyEnglishLocale(context: BrowserContext): Promise<void> {
  await applyLocale(context, "en");
}

/** Selects the UI theme by writing the persisted record of the UI store before any page script. */
export async function applyTheme(context: BrowserContext, theme: ThemeId): Promise<void> {
  await context.addInitScript(
    ({ key, value }) => {
      try {
        const stored = JSON.parse(window.localStorage.getItem(key) ?? "{}");
        window.localStorage.setItem(
          key,
          JSON.stringify({ version: 0, ...stored, state: { ...stored.state, theme: value } }),
        );
      } catch {
        // Ignore storage errors in restricted contexts.
      }
    },
    { key: UI_STORE_KEY, value: theme },
  );
}

/** Signs in through the real `/login` screen (writes access token in memory + HttpOnly refresh cookie). */
export async function signInViaUi(
  page: Page,
  username: string,
  password: string,
  locale: Locale = "en",
): Promise<void> {
  const { login } = MESSAGES[locale].auth;
  await page.goto("/login");
  await page.getByLabel(login.username).fill(username);
  await page.getByLabel(login.password, { exact: true }).fill(password);
  await page.getByRole("button", { name: login.submit }).click();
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
