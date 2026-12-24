import { expect } from "@playwright/test";
import type { Locale } from "../../../i18n/config";
import { recordHelp } from "../recorder";
import { createDemoUser } from "./demo";
import { SHOWN_API_KEY, swapCreatedKey } from "./secrets";
import { projectUrl } from "./shop";

const KEY_NAME = "order-service";

const SOURCE_NAME: Record<Locale, string> = { tr: "Sipariş servisi", en: "Order service" };

recordHelp("api-key", {
  async setup({ api, locale }) {
    const user = await createDemoUser(api, locale);
    await api.createHttpSource(user.token, user.project.id, SOURCE_NAME[locale]);
    return user;
  },

  async prepare({ context, mocks }) {
    await context.grantPermissions(["clipboard-read", "clipboard-write"]);
    await swapCreatedKey(mocks);
  },

  async open(page, user, t) {
    await page.goto(projectUrl(user, "api-keys"));
    await expect(page.getByText(t("apiKeys.empty"))).toBeVisible();
  },

  async run({ page, t, step, point, type, pause }) {
    const create = page.getByRole("button", { name: t("apiKeys.create"), exact: true });
    const dialog = page.getByRole("dialog", { name: t("apiKeys.form.title") });
    const name = dialog.getByLabel(t("apiKeys.form.name"), { exact: true });
    const scopes = dialog.getByRole("group", { name: t("apiKeys.form.scopes") });
    const expiry = dialog.getByLabel(t("apiKeys.form.expiry"));
    const submit = dialog.getByRole("button", { name: t("apiKeys.form.submit"), exact: true });
    const created = page.getByRole("dialog", { name: t("apiKeys.created.title") });

    await step("open", create, 3_200);
    await create.click();

    await step("name", name);
    await type(name, KEY_NAME);
    await pause(2_000);

    const scope = (value: string) => scopes.getByRole("checkbox", { name: new RegExp(value) });
    const source = dialog.getByLabel(t("apiKeys.form.source"), { exact: true });
    await step("scope", scopes, 1_200);
    await point(scope("deployments:write"));
    await pause(500);
    await scope("deployments:write").uncheck();
    await pause(700);
    await point(scope("logs:ingest"));
    await pause(500);
    await scope("logs:ingest").check();
    await point(source);
    await pause(900);
    await source.selectOption({ index: 1 });
    await pause(1_200);

    await step("expiry", expiry, 2_000);
    await expiry.selectOption("90");
    await pause(2_500);

    await step("copy", submit, 800);
    await submit.click();
    const token = created.getByTestId("api-key-token");
    await expect(token).toHaveText(SHOWN_API_KEY);
    await expect(created).not.toContainText(/localhost|127\.0\.0\.1/);
    await point(token);
    await pause(600);
    const copy = created.getByRole("button", { name: t("apiKeys.created.copy"), exact: true });
    await point(copy);
    await pause(400);
    await copy.click();
    await pause(600);
    const done = created.getByRole("button", { name: t("apiKeys.created.done"), exact: true });
    await point(done);
    await pause(500);
    await done.click();
    await expect(created).toBeHidden();
    await point(page.getByRole("row").filter({ hasText: KEY_NAME }));
  },
});
