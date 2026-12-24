import { expect } from "@playwright/test";
import type { Locale } from "../../../i18n/config";
import { answerChanged, answerWith } from "../mocks";
import { recordHelp } from "../recorder";
import { createDemoUser } from "./demo";
import { addedSourceCard, mockSavedSource, openSources, sourcesUi } from "./sources";

const SOURCE_NAME: Record<Locale, string> = { tr: "Mağaza API", en: "Store API" };

recordHelp("source-host", {
  setup: ({ api, locale }) => createDemoUser(api, locale),

  async prepare({ mocks }) {
    // Docker sources are a permission the trial stack's workspaces do not have.
    await mocks.on("GET", /\/api\/v1\/workspaces$/, (route) =>
      answerChanged<Array<{ allow_host_sources: boolean }>>(route, (workspaces) => {
        for (const workspace of workspaces) workspace.allow_host_sources = true;
      }),
    );
    await mocks.on("POST", /\/api\/v1\/sources\/test-config$/, (route) =>
      answerWith(route, { connected: true }),
    );
    await mockSavedSource(mocks);
  },

  open: openSources,

  async run({ page, locale, t, step, point, type, pause }) {
    const ui = sourcesUi(page, t);
    const container = ui.dialog.getByLabel(t("sources.wizard.container"));
    const dockerHost = ui.dialog.getByLabel(t("sources.wizard.dockerHost"));

    await step("type", ui.add, 3_000);
    await ui.add.click();
    await point(ui.typeCard("DOCKER"));
    await pause(3_000);
    await ui.typeCard("DOCKER").click();

    await step("fill", ui.name, 900);
    await type(ui.name, SOURCE_NAME[locale]);
    await point(container);
    await type(container, "shop-api");
    await pause(600);
    await point(dockerHost);
    await pause(1_200);
    await point(ui.next);
    await pause(600);
    await ui.next.click();

    await step("test", ui.test, 3_000);
    await ui.test.click();
    await expect(ui.testOk).toBeVisible();
    await point(ui.testOk);
    await pause(3_900);

    await step("save", ui.save, 2_800);
    await ui.save.click();
    await point(await addedSourceCard(page, t, SOURCE_NAME[locale]));
    await pause(2_000);
  },
});
