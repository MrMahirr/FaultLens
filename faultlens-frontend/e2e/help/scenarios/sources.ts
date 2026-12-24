/** What the source scenarios share: the sources page, its wizard and a mocked saved source. */
import { expect, type Page } from "@playwright/test";
import type { ProvisionedUser } from "../../helpers/api";
import { answerChanged, answerWith, type HelpMocks } from "../mocks";
import type { Translator } from "../recorder";
import { projectUrl } from "./shop";

export function sourcesUi(page: Page, t: Translator) {
  const dialog = page.getByRole("dialog", { name: t("sources.wizard.title") });
  const button = (name: string) => dialog.getByRole("button", { name, exact: true });
  return {
    add: page.getByRole("button", { name: t("sources.add"), exact: true }),
    dialog,
    typeCard: (type: "HTTP" | "SSH" | "DOCKER") =>
      dialog
        .getByRole("button")
        .filter({ has: page.getByText(t(`sources.types.${type}`), { exact: true }) }),
    name: dialog.getByLabel(t("sources.wizard.name")),
    next: button(t("sources.wizard.next")),
    test: button(t("sources.wizard.test")),
    testOk: dialog.getByText(t("sources.wizard.testOk"), { exact: true }),
    save: button(t("sources.wizard.save")),
  };
}

export async function openSources(page: Page, user: ProvisionedUser, t: Translator): Promise<void> {
  await page.goto(projectUrl(user, "sources"));
  await expect(sourcesUi(page, t).add).toBeVisible();
}

/** The new card, once the wizard has closed; the toast stays in the far corner, off the card. */
export async function addedSourceCard(page: Page, t: Translator, name: string) {
  await expect(sourcesUi(page, t).dialog).toBeHidden();
  const card = page.getByRole("article", { name });
  await expect(card).toBeVisible();
  return card;
}

const SECRET_KEYS = ["password", "privateKey", "passphrase"];

/** The backend never returns secrets, only a mask. */
function masked(config: string): string {
  const parsed = JSON.parse(config) as Record<string, string>;
  for (const key of SECRET_KEYS) if (parsed[key]) parsed[key] = "••••••••";
  return JSON.stringify(parsed);
}

/**
 * Answers the save of a source the stack cannot really collect from, and from then on lists it
 * after the real sources.
 */
export async function mockSavedSource(mocks: HelpMocks): Promise<void> {
  const list = /\/api\/v1\/sources$/;
  await mocks.on("POST", list, async (route) => {
    const sent = route.request().postDataJSON() as { name: string; type: string; config: string };
    const now = new Date().toISOString();
    const source = {
      id: 9001,
      name: sent.name,
      type: sent.type,
      config: masked(sent.config),
      enabled: true,
      status: "CONNECTED",
      health: "CONNECTED",
      created_at: now,
      last_seen_at: now,
      last_error: null,
      last_error_at: null,
      collector_instance: "collector-1",
    };
    await mocks.on("GET", list, (listRoute) =>
      answerChanged<unknown[]>(listRoute, (sources) => sources.push(source)),
    );
    await answerWith(route, source, 201);
  });
}
