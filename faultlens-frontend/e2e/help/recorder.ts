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
import { placeMarker } from "./markers";
import { HelpMocks } from "./mocks";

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

/** The signed-in page of one variant, as scenarios see it. */
export interface Scene {
  context: BrowserContext;
  page: Page;
  locale: Locale;
  t: Translator;
  user: ProvisionedUser;
  api: FaultLensApi;
  mocks: HelpMocks;
}

export interface RecordContext extends Scene {
  /** Starts the next help step: lens ring and pointer on `target`, chapter time, pause. */
  step(id: string, target: Locator, readMs?: number): Promise<void>;
  /** Moves the lens ring within the current step. */
  point(target: Locator): Promise<void>;
  /** Types at human speed. */
  type(target: Locator, text: string): Promise<void>;
  /** A reading pause; skipped in dry runs. */
  pause(ms?: number): Promise<void>;
}

export interface CaptureContext extends Scene {
  /** Puts the next numbered marker, the one of step `id`, on `target`. */
  mark(id: string, target: Locator): Promise<void>;
}

interface StageScenario {
  setup(ctx: { api: FaultLensApi; locale: Locale }): Promise<ProvisionedUser>;
  /** Installs mocked answers and display-only changes before the first page loads. */
  prepare?(scene: Scene): Promise<void>;
  /** Brings the signed-in page to the start screen, before anything is recorded. */
  open(page: Page, user: ProvisionedUser, t: Translator): Promise<void>;
}

export interface HelpScenario extends StageScenario {
  run(ctx: RecordContext): Promise<void>;
}

export interface CaptureScenario extends StageScenario {
  run(ctx: CaptureContext): Promise<void>;
}

interface Variant {
  topic: HelpTopicId;
  locale: Locale;
  theme: ThemeId;
  dry: boolean;
}

interface Fixtures {
  browser: Browser;
  request: APIRequestContext;
}

/** What a finished take went through, and how to keep it once every check has passed. */
interface Take {
  steps: string[];
  save(): Promise<void>;
}

/** Where the files of a variant go; the `.json` marks a complete take for the build. */
function takeFiles({ topic, locale, theme }: Variant, testInfo: TestInfo) {
  const dir = join(dirname(testInfo.config.configFile!), RECORDINGS_DIR);
  const base = join(dir, mediaBaseName({ topic, locale, theme }));
  return { dir, video: `${base}.webm`, image: `${base}.png`, json: `${base}.json` };
}

async function writeTake(path: string, take: object): Promise<void> {
  await writeFile(path, `${JSON.stringify(take, null, 2)}\n`);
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

/**
 * The set-up videos and screenshots share: own user, language and theme, nothing external, signed
 * in and calm on the start screen. The take is kept only if it covered every step in order, asked
 * nothing external and used every mocked answer.
 */
async function onStage(
  variant: Variant,
  scenario: StageScenario,
  { browser, request }: Fixtures,
  testInfo: TestInfo,
  perform: (scene: Scene) => Promise<Take>,
): Promise<void> {
  const { topic, locale, theme, dry } = variant;
  const files = takeFiles(variant, testInfo);
  if (!dry) {
    // A run that fails must not leave the previous take for the build to pick up.
    await rm(files.json, { force: true });
    await mkdir(files.dir, { recursive: true });
  }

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
    const mocks = new HelpMocks(context);
    const scene: Scene = { context, page, locale, t, user, api, mocks };

    await scenario.prepare?.(scene);
    await signInViaUi(page, user.username, user.password, locale);
    await page.waitForURL(/\/w\//);
    await scenario.open(page, user, t);
    await waitUntilCalm(page);

    const take = await perform(scene);

    assertStepOrder(HELP_TOPICS[topic].steps, take.steps, mediaBaseName({ topic, locale, theme }));
    expect([...blocked], "requests to external hosts").toEqual([]);
    expect(mocks.unused(), "mocked answers the app never asked for").toEqual([]);
    if (!dry) await take.save();
  } finally {
    await context.close();
  }
}

/** The focus outline of the field just used reads as a second highlight. */
function blurFocus(page: Page): Promise<void> {
  return page.evaluate(() => (document.activeElement as HTMLElement | null)?.blur());
}

async function film(
  variant: Variant,
  scenario: HelpScenario,
  files: ReturnType<typeof takeFiles>,
  scene: Scene,
): Promise<Take> {
  const { dry } = variant;
  const { page } = scene;
  if (!dry) {
    await page.screencast.start({ path: files.video, size: VIDEO_SIZE, quality: 100 });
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
    ...scene,
    pause,
    point,
    step: async (id, target, readMs) => {
      await blurFocus(page);
      await point(target);
      steps.push({ step: id, startMs: Date.now() - startedAt });
      await restPointer(target);
      await pause(readMs);
    },
    type: (target, text) => target.pressSequentially(text, { delay: dry ? 0 : PACE.keystroke }),
  });
  await pause(PACE.result);

  return {
    steps: steps.map((entry) => entry.step),
    save: async () => {
      const durationMs = Date.now() - startedAt;
      await page.screencast.stop();
      await writeTake(files.json, { durationMs, steps });
    },
  };
}

async function shoot(
  scenario: CaptureScenario,
  files: ReturnType<typeof takeFiles>,
  scene: Scene,
): Promise<Take> {
  const { page } = scene;
  const steps: string[] = [];
  // Out of the way: a card under the pointer would look chosen.
  await page.mouse.move(0, 0);
  await blurFocus(page);
  await scenario.run({
    ...scene,
    mark: async (id, target) => {
      steps.push(id);
      await placeMarker(page, target, steps.length);
    },
  });

  return {
    steps,
    save: async () => {
      await page.screenshot({ path: files.image, animations: "disabled" });
      await writeTake(files.json, { kind: "image", steps });
    },
  };
}

/**
 * One test per language and theme of a help topic. `HELP_TOPIC`, `HELP_LOCALE` and `HELP_THEME`
 * narrow the set; `HELP_DRY=1` walks the flow once per language (default theme) and keeps nothing.
 */
function declareVariants(
  topic: HelpTopicId,
  media: "video" | "image",
  run: (variant: Variant, fixtures: Fixtures, testInfo: TestInfo) => Promise<void>,
): void {
  if (HELP_TOPICS[topic].media !== media) {
    throw new Error(`The help topic "${topic}" does not show ${media} media`);
  }
  const { HELP_TOPIC, HELP_LOCALE, HELP_THEME, HELP_DRY } = process.env;
  if (HELP_TOPIC && HELP_TOPIC !== topic) return;
  const dry = HELP_DRY === "1";
  const themes = dry ? [DEFAULT_THEME] : selected(THEMES, HELP_THEME);

  for (const locale of selected(LOCALES, HELP_LOCALE)) {
    for (const theme of themes) {
      test(`${topic} ${locale} ${theme}`, async ({ browser, request }, testInfo) => {
        await run({ topic, locale, theme, dry }, { browser, request }, testInfo);
      });
    }
  }
}

/** Declares the video recordings of a help topic. */
export function recordHelp(topic: HelpTopicId, scenario: HelpScenario): void {
  declareVariants(topic, "video", (variant, fixtures, testInfo) =>
    onStage(variant, scenario, fixtures, testInfo, (scene) =>
      film(variant, scenario, takeFiles(variant, testInfo), scene),
    ),
  );
}

/** Declares the annotated screenshots of a help topic that needs no video. */
export function captureHelp(topic: HelpTopicId, scenario: CaptureScenario): void {
  declareVariants(topic, "image", (variant, fixtures, testInfo) =>
    onStage(variant, scenario, fixtures, testInfo, (scene) =>
      shoot(scenario, takeFiles(variant, testInfo), scene),
    ),
  );
}
