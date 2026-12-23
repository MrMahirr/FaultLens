import { mkdir, rm, writeFile } from "node:fs/promises";
import { dirname, join } from "node:path";
import {
  expect,
  test,
  type APIRequestContext,
  type Browser,
  type BrowserContext,
  type Locator,
  type Page,
  type TestInfo,
} from "@playwright/test";
import { createTranslator } from "next-intl";
import { HELP_TOPICS } from "../../features/help/lib/topics";
import type { HelpTopicId } from "../../features/help/types/help.types";
import { LOCALES, type Locale } from "../../i18n/config";
import { MESSAGES, type Messages } from "../../messages";
import { RECORDINGS_DIR, assertStepOrder, mediaBaseName } from "../../scripts/help/manifest";
import { DEFAULT_THEME, THEMES, type ThemeId } from "../../shared/lib/theme";
import { applyLocale, applyTheme, signInViaUi } from "../fixtures";
import { FaultLensApi, type ProvisionedUser } from "../helpers/api";
import { E2E_BASE_URL } from "../helpers/env";
import { MailpitClient } from "../helpers/mailpit";
import { moveLensRing } from "./lensRing";

/** Video frame and viewport: large enough to read inside the 480 px help panel. */
const VIDEO_SIZE = { width: 960, height: 600 };
const TIME_ZONE = "Europe/Istanbul";
const LOCAL_HOSTS = new Set(["localhost", "127.0.0.1"]);

/** Reading pace in milliseconds. */
const PACE = {
  step: 1_800,
  keystroke: 85,
  action: 700,
  result: 2_000,
};

export type Translator = ReturnType<typeof createTranslator<Messages>>;

export interface RecordContext {
  page: Page;
  locale: Locale;
  t: Translator;
  user: ProvisionedUser;
  /** Starts the next help step: lens ring and pointer on `target`, chapter time, pause. */
  step(id: string, target: Locator): Promise<void>;
  /** Moves the lens ring within the current step. */
  point(target: Locator): Promise<void>;
  /** Types at human speed. */
  type(target: Locator, text: string): Promise<void>;
  /** A reading pause; skipped in dry runs. */
  pause(ms?: number): Promise<void>;
}

export interface HelpScenario {
  setup(ctx: { api: FaultLensApi; locale: Locale }): Promise<ProvisionedUser>;
  /** Brings the signed-in page to the start screen, before the recording starts. */
  open(page: Page, user: ProvisionedUser, t: Translator): Promise<void>;
  run(ctx: RecordContext): Promise<void>;
}

interface Variant {
  topic: HelpTopicId;
  locale: Locale;
  theme: ThemeId;
  dry: boolean;
}

function selected<T extends string>(all: readonly T[], wanted: string | undefined): readonly T[] {
  return wanted ? all.filter((value) => value === wanted) : all;
}

function translator(locale: Locale): Translator {
  return createTranslator<Messages>({
    locale,
    messages: MESSAGES[locale],
    timeZone: TIME_ZONE,
    onError: (error) => {
      throw error;
    },
  });
}

const NETWORK_PROTOCOLS = new Set(["http:", "https:", "ws:", "wss:"]);

function isExternal(url: URL): boolean {
  return NETWORK_PROTOCOLS.has(url.protocol) && !LOCAL_HOSTS.has(url.hostname);
}

/** Recordings must not reach anything outside this machine; returns the attempts. */
async function blockExternalRequests(context: BrowserContext): Promise<Set<string>> {
  const blocked = new Set<string>();
  await context.route(isExternal, (route) => {
    blocked.add(route.request().url());
    return route.abort();
  });
  await context.routeWebSocket(isExternal, (socket) => {
    blocked.add(socket.url());
    void socket.close();
  });
  // Routes only see the first URL of a request; this also catches where a redirect leads.
  context.on("request", (request) => {
    if (isExternal(new URL(request.url()))) blocked.add(request.url());
  });
  return blocked;
}

/**
 * Puts the pointer near the right end of `target`, where forms have no text: in the middle it
 * would cover the value or the tick the step is about.
 */
async function restPointer(target: Locator): Promise<void> {
  const box = await target.boundingBox();
  if (!box) throw new Error("The step target is not visible");
  await target.hover({
    position: { x: box.width - Math.min(box.width / 2, 48), y: box.height / 2 },
  });
}

/** Fonts loaded, network quiet and no toast left on screen. */
async function waitUntilCalm(page: Page): Promise<void> {
  await page.waitForLoadState("networkidle");
  await page.evaluate(() => document.fonts.ready);
  await expect(page.locator('[data-rht-toaster] [role="status"]')).toHaveCount(0);
}

async function record(
  { topic, locale, theme, dry }: Variant,
  scenario: HelpScenario,
  { browser, request }: { browser: Browser; request: APIRequestContext },
  testInfo: TestInfo,
): Promise<void> {
  const name = mediaBaseName({ topic, locale, theme });
  const outDir = join(dirname(testInfo.config.configFile!), RECORDINGS_DIR);
  const videoPath = join(outDir, `${name}.webm`);
  const timelinePath = join(outDir, `${name}.json`);

  // A run that fails must not leave the previous take for the build to pick up.
  if (!dry) await rm(timelinePath, { force: true });

  const api = new FaultLensApi(request, new MailpitClient(request));
  const user = await scenario.setup({ api, locale });
  const context = await browser.newContext({
    baseURL: E2E_BASE_URL,
    viewport: VIDEO_SIZE,
    deviceScaleFactor: 1,
    locale: locale === "tr" ? "tr-TR" : "en-GB",
    timezoneId: TIME_ZONE,
    // A service worker would answer requests out of reach of the block above.
    serviceWorkers: "block",
  });
  try {
    const blocked = await blockExternalRequests(context);
    await applyLocale(context, locale);
    await applyTheme(context, theme);
    const page = await context.newPage();
    const t = translator(locale);

    await signInViaUi(page, user.username, user.password, locale);
    await page.waitForURL(/\/w\//);
    await scenario.open(page, user, t);
    await waitUntilCalm(page);

    if (!dry) {
      await mkdir(outDir, { recursive: true });
      await page.screencast.start({ path: videoPath, size: VIDEO_SIZE, quality: 100 });
      // The action titles are English API names, so only the pointer is shown.
      await page.screencast.showActions({
        cursor: "pointer",
        duration: PACE.action,
        style: { title: "display: none" },
      });
    }
    const startedAt = Date.now();
    const steps: Array<{ step: string; startMs: number }> = [];
    const pause = async (ms: number = PACE.step) => {
      if (!dry) await page.waitForTimeout(ms);
    };
    const point = (target: Locator) => moveLensRing(page, target, !dry);

    await pause(PACE.action);
    await scenario.run({
      page,
      locale,
      t,
      user,
      pause,
      point,
      step: async (id, target) => {
        // The field typed into keeps the app's focus outline, which reads as a second highlight.
        await page.evaluate(() => (document.activeElement as HTMLElement | null)?.blur());
        await point(target);
        steps.push({ step: id, startMs: Date.now() - startedAt });
        await restPointer(target);
        await pause();
      },
      type: (target, text) => target.pressSequentially(text, { delay: dry ? 0 : PACE.keystroke }),
    });
    await pause(PACE.result);

    assertStepOrder(
      HELP_TOPICS[topic].steps,
      steps.map((entry) => entry.step),
      name,
    );
    expect([...blocked], "requests to external hosts").toEqual([]);

    if (!dry) {
      const durationMs = Date.now() - startedAt;
      await page.screencast.stop();
      await writeFile(timelinePath, `${JSON.stringify({ durationMs, steps }, null, 2)}\n`);
    }
  } finally {
    await context.close();
  }
}

/**
 * Declares one recording per language and theme for a help topic. `HELP_TOPIC`, `HELP_LOCALE`
 * and `HELP_THEME` narrow the set; `HELP_DRY=1` runs the flow once per language (default theme)
 * without video or pauses.
 */
export function recordHelp(topic: HelpTopicId, scenario: HelpScenario): void {
  const { HELP_TOPIC, HELP_LOCALE, HELP_THEME, HELP_DRY } = process.env;
  if (HELP_TOPIC && HELP_TOPIC !== topic) return;
  const dry = HELP_DRY === "1";
  const themes = dry ? [DEFAULT_THEME] : selected(THEMES, HELP_THEME);

  for (const locale of selected(LOCALES, HELP_LOCALE)) {
    for (const theme of themes) {
      test(`${topic} ${locale} ${theme}`, async ({ browser, request }, testInfo) => {
        await record({ topic, locale, theme, dry }, scenario, { browser, request }, testInfo);
      });
    }
  }
}
