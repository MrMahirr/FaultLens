import { expect } from "@playwright/test";
import type { Locale } from "../../../i18n/config";
import { answerChanged } from "../mocks";
import { PUBLIC_API_ADDRESS, showPublicApiAddress } from "../publicAddress";
import { recordHelp } from "../recorder";
import { createDemoUser } from "./demo";
import { openSources, sourcesUi } from "./sources";

const SOURCE_NAME: Record<Locale, string> = { tr: "Sipariş servisi", en: "Order service" };

/** Stands in for the key on screen; the real one never leaves the test. */
const SHOWN_KEY = "flk_example_key_not_a_real_one";

let realKey = "";

recordHelp("source-http", {
  setup: ({ api, locale }) => createDemoUser(api, locale),

  async prepare({ context, mocks }) {
    await showPublicApiAddress(context);
    // The record sent below is an error; its alerts (server text, one language) would cover the wizard.
    await mocks.silence(/\/ws\/logs$/);
    await mocks.on("POST", /\/api\/v1\/api-keys$/, (route) =>
      answerChanged<{ token: string }>(route, (created) => {
        realKey = created.token;
        created.token = SHOWN_KEY;
      }),
    );
  },

  open: openSources,

  async run({ page, locale, t, user, api, step, point, type, pause }) {
    const ui = sourcesUi(page, t);
    const createKey = ui.dialog.getByRole("button", { name: t("sources.ingest.createKey") });
    const curl = ui.dialog.locator(`pre[aria-label="${t("sources.ingest.jsonTitle")}"]`);
    const done = ui.dialog.getByRole("button", { name: t("sources.ingest.done") });

    await step("type", ui.add);
    await ui.add.click();
    await point(ui.typeCard("HTTP"));
    await pause(1_200);
    await ui.typeCard("HTTP").click();

    await step("name", ui.name);
    await type(ui.name, SOURCE_NAME[locale]);
    await pause(900);
    await point(ui.next);
    await pause(900);
    await ui.next.click();

    await step("test", ui.test);
    await ui.test.click();
    await expect(ui.testOk).toBeVisible();
    await pause(1_200);
    await point(ui.save);
    await pause(900);
    await ui.save.click();

    await step("key", createKey);
    await createKey.click();
    const key = ui.dialog.locator('pre[aria-label="API key"]');
    await expect(key).toHaveText(SHOWN_KEY);
    await point(key);
    await pause(2_600);

    await step("send", curl);
    await expect(curl).toContainText(PUBLIC_API_ADDRESS);
    await expect(curl).toContainText(SHOWN_KEY);
    await expect(ui.dialog).not.toContainText(/localhost|127\.0\.0\.1/);
    // Do what the person would: send the record the example shows, with the real key.
    const shown = /-d '([\s\S]*)'/.exec(await curl.innerText());
    if (!shown) throw new Error("The curl example no longer carries a -d body");
    // Unchanged, so an example whose record would not show on the Logs page fails the recording.
    const records = JSON.parse(shown[1]) as Array<{ message: string }>;
    await api.ingest(realKey, records);
    await api.waitForLogGroup(user.token, user.project.id, records[0].message);
    await pause(3_500);

    await step("verify", done, 600);
    await done.click();
    const menu = page.getByRole("button", { name: t("shell.toggleMenu") });
    await point(menu);
    await menu.click();
    const logs = page.getByRole("link", { name: t("nav.logs"), exact: true });
    await point(logs);
    await pause(500);
    await logs.click();
    const received = page.getByText(records[0].message, { exact: true }).first();
    await expect(received).toBeVisible();
    await point(page.getByRole("row").filter({ has: received }));
  },
});
