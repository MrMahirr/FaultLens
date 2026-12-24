import type { Page } from "@playwright/test";
import rawManifest from "../features/help/lib/media.manifest.json";
import type { HelpMediaManifest, HelpTopicId } from "../features/help/types/help.types";
import { MESSAGES } from "../messages";
import { DEFAULT_THEME } from "../shared/lib/theme";
import { expect, requireStackCapability, signInViaUi, test } from "./fixtures";
import type { FaultLensApi, ProvisionedUser } from "./helpers/api";

const EN = MESSAGES.en;
const MANIFEST = rawManifest as HelpMediaManifest;

function helpButtonName(topic: HelpTopicId): string {
  return EN.help.ui.buttonLabel.replace("{topic}", EN.help.topics[topic].title);
}

function playStepName(stepTitle: string): string {
  return EN.help.ui.playFromStep.replace("{step}", stepTitle);
}

function alarmRuleVideoEntry() {
  const entry = MANIFEST["alarm-rule"]?.en?.[DEFAULT_THEME];
  if (!entry || entry.kind !== "video" || !entry.chapters || entry.chapters.length < 4) {
    throw new Error(`Missing alarm-rule video chapters for en/${DEFAULT_THEME} in media manifest`);
  }
  return { src: entry.src, chapters: entry.chapters };
}

async function signInFreshUser(
  page: Page,
  api: FaultLensApi,
  prefix: string,
): Promise<ProvisionedUser> {
  const config = await api.getAuthConfig();
  requireStackCapability(
    config.registration_enabled,
    "REGISTRATION_ENABLED is false on this stack",
  );

  const user = await api.registerAndVerifyUser({ prefix });
  await signInViaUi(page, user.username, user.password);
  await page.waitForURL(/\/w\/[^/]+\/p\/[^/]+\/dashboard$/);
  return user;
}

function alarmsPath(user: ProvisionedUser): string {
  const ws = encodeURIComponent(user.workspace.slug);
  const project = encodeURIComponent(user.project.slug);
  return `/w/${ws}/p/${project}/alarms`;
}

test.describe("Contextual help", () => {
  test("plays step 3 from the manifest chapter and marks it active", async ({ page, api }) => {
    const user = await signInFreshUser(page, api, "helpstep");
    const { chapters } = alarmRuleVideoEntry();
    const step3 = chapters[2];
    const step4 = chapters[3];
    const steps = EN.help.topics["alarm-rule"].steps as Record<string, { title: string }>;
    const step3Title = steps[step3.step].title;

    await page.goto(alarmsPath(user));
    await page.getByRole("tab", { name: EN.alarms.tabs.rules }).click();
    await page.getByRole("button", { name: helpButtonName("alarm-rule") }).click();

    const panel = page.getByRole("dialog", { name: EN.help.topics["alarm-rule"].title });
    await expect(panel).toBeVisible();

    const step3Button = panel.getByRole("button", { name: playStepName(step3Title) });
    await step3Button.click();

    const video = panel.locator("video");
    const startSec = step3.startMs / 1000;
    const nextSec = step4.startMs / 1000;
    const readPlayingTime = () =>
      video.evaluate((el: HTMLVideoElement) => (!el.paused && !el.ended ? el.currentTime : -1));

    await expect.poll(readPlayingTime).toBeGreaterThan(startSec);

    const playedSec = await video.evaluate((el: HTMLVideoElement) => el.currentTime);
    expect(playedSec).toBeLessThan(nextSec);
    await expect(step3Button).toHaveAttribute("aria-current", "step");
  });

  test("closes only help on Escape inside the new rule dialog and keeps the typed name", async ({
    page,
    api,
  }) => {
    const user = await signInFreshUser(page, api, "helpform");
    const ruleName = "Payment gateway timeout";

    await page.goto(alarmsPath(user));
    await page.getByRole("button", { name: EN.alarms.newRule }).click();

    const form = page.getByRole("dialog", { name: EN.alarms.form.title });
    await expect(form).toBeVisible();

    const nameInput = form.getByLabel(EN.alarms.form.name);
    await nameInput.fill(ruleName);
    await expect(nameInput).toHaveValue(ruleName);

    await form.getByRole("button", { name: helpButtonName("alarm-rule") }).click();
    const helpDialog = page.getByRole("dialog", { name: EN.help.topics["alarm-rule"].title });
    await expect(helpDialog).toBeVisible();
    await expect(helpDialog).not.toHaveAttribute("aria-modal");

    await page.keyboard.press("Escape");
    await expect(helpDialog).toBeHidden();
    await expect(form).toBeVisible();
    await expect(nameInput).toHaveValue(ruleName);
  });

  test("keeps docked help usable beside new rule dialog and restores topic on Escape", async ({
    page,
    api,
  }) => {
    const user = await signInFreshUser(page, api, "helpdock");
    const ruleName = "Database connection spike";
    const { chapters } = alarmRuleVideoEntry();
    const step3 = chapters[2];
    const steps = EN.help.topics["alarm-rule"].steps as Record<string, { title: string }>;
    const step3Title = steps[step3.step].title;

    await page.goto(alarmsPath(user));
    await page.getByRole("button", { name: helpButtonName("alarm-triage") }).click();

    const pagePanel = page.getByRole("dialog", { name: EN.help.topics["alarm-triage"].title });
    await expect(pagePanel).toBeVisible();

    await page.getByRole("button", { name: EN.alarms.newRule }).click();
    const form = page.getByRole("dialog", { name: EN.alarms.form.title });
    await expect(form).toBeVisible();

    const rulePanel = page.getByRole("dialog", { name: EN.help.topics["alarm-rule"].title });
    await expect(rulePanel).toBeVisible();
    await expect(rulePanel).not.toHaveAttribute("aria-modal");

    const [formBox, panelBox] = await Promise.all([form.boundingBox(), rulePanel.boundingBox()]);
    expect(formBox).not.toBeNull();
    expect(panelBox).not.toBeNull();
    expect(formBox!.x + formBox!.width).toBeLessThanOrEqual(panelBox!.x);

    const step3Button = rulePanel.getByRole("button", { name: playStepName(step3Title) });
    await step3Button.click();

    const video = rulePanel.locator("video");
    const startSec = step3.startMs / 1000;
    const readPlayingTime = () =>
      video.evaluate((el: HTMLVideoElement) => (!el.paused && !el.ended ? el.currentTime : -1));
    await expect.poll(readPlayingTime).toBeGreaterThan(startSec);
    await expect(step3Button).toHaveAttribute("aria-current", "step");

    const nameInput = form.getByLabel(EN.alarms.form.name);
    await nameInput.fill(ruleName);
    await expect(nameInput).toHaveValue(ruleName);

    await page.keyboard.press("Escape");
    await expect(form).toBeHidden();
    await expect(pagePanel).toBeVisible();
  });

  test("opens on Enter, keeps Tab usable, and returns focus on Escape", async ({ page, api }) => {
    const user = await signInFreshUser(page, api, "helpkbd");

    await page.goto(alarmsPath(user));
    await page.getByRole("tab", { name: EN.alarms.tabs.rules }).click();

    const helpButton = page.getByRole("button", { name: helpButtonName("alarm-rule") });
    await helpButton.focus();
    await expect(helpButton).toBeFocused();

    await page.keyboard.press("Enter");
    const panel = page.getByRole("dialog", { name: EN.help.topics["alarm-rule"].title });
    await expect(panel).toBeVisible();

    const closeButton = panel.getByRole("button", { name: EN.help.ui.close });
    await expect(closeButton).toBeFocused();

    await page.keyboard.press("Tab");
    await expect(closeButton).not.toBeFocused();
    const isFocusInsidePanel = () => panel.evaluate((el) => el.contains(document.activeElement));
    await expect.poll(isFocusInsidePanel).toBe(true);

    await page.keyboard.press("Escape");
    await expect(panel).toBeHidden();
    await expect(helpButton).toBeFocused();
  });

  test("leaves one panel open when opening a second notification card help", async ({
    page,
    api,
  }) => {
    await signInFreshUser(page, api, "helpnotif");

    await page.goto("/account");
    await page
      .getByRole("navigation", { name: EN.account.sections })
      .getByRole("link", { name: EN.account.tabs.notifications })
      .click();
    const heading = page.getByRole("heading", { name: EN.settings.notifications.title });
    await expect(heading).toBeVisible();

    await page.getByRole("button", { name: helpButtonName("notify-email") }).click();
    const emailPanel = page.getByRole("dialog", { name: EN.help.topics["notify-email"].title });
    await expect(emailPanel).toBeVisible();
    await expect(page.getByRole("dialog")).toHaveCount(1);

    await page.getByRole("button", { name: helpButtonName("notify-slack") }).click();
    const slackPanel = page.getByRole("dialog", { name: EN.help.topics["notify-slack"].title });
    await expect(slackPanel).toBeVisible();
    await expect(emailPanel).toBeHidden();
    await expect(page.getByRole("dialog")).toHaveCount(1);
  });

  test("answers video Range requests with 206 and immutable cache header only with v", async ({
    request,
  }) => {
    const { src } = alarmRuleVideoEntry();

    const versioned = await request.get(src, {
      headers: { Range: "bytes=0-1023" },
    });
    expect(versioned.status()).toBe(206);
    expect(versioned.headers()["cache-control"]).toBe("public, max-age=31536000, immutable");
    expect(versioned.headers()["content-range"]).toMatch(/^bytes 0-1023\/\d+$/);
    expect((await versioned.body()).byteLength).toBe(1024);

    const unversioned = await request.get(src.split("?")[0], {
      headers: { Range: "bytes=0-1023" },
    });
    expect(unversioned.status()).toBe(206);
    expect(unversioned.headers()["cache-control"] ?? "").not.toContain("immutable");
  });
});
