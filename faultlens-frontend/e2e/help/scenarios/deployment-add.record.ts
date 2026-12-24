import { expect } from "@playwright/test";
import { PUBLIC_API_ADDRESS, showPublicApiAddress } from "../publicAddress";
import { recordHelp } from "../recorder";
import { createDemoUser } from "./demo";
import { centre } from "./scroll";
import { projectUrl } from "./shop";

const SERVICE = "payment-service";
const DAY = 24 * 60 * 60 * 1000;

recordHelp("deployment-add", {
  async setup({ api, locale }) {
    const user = await createDemoUser(api, locale);
    for (const [version, daysAgo] of [
      ["v2.2.0", 6],
      ["v2.3.0", 2],
    ] as const) {
      await api.createDeployment(user.token, user.project.id, {
        serviceName: SERVICE,
        version,
        deployedAt: new Date(Date.now() - daysAgo * DAY),
        deployedBy: "ci",
      });
    }
    return user;
  },

  async prepare({ context }) {
    await showPublicApiAddress(context);
    await context.grantPermissions(["clipboard-read", "clipboard-write"]);
  },

  async open(page, user, t) {
    await page.goto(projectUrl(user, "deployments"));
    await expect(
      page.getByRole("list", { name: t("deployments.timeline") }).getByRole("article"),
    ).toHaveCount(2);
  },

  async run({ page, t, step, point, type, pause }) {
    const records = page
      .getByRole("list", { name: t("deployments.timeline") })
      .getByRole("article");
    const add = page.getByRole("button", { name: t("deployments.add"), exact: true });
    const dialog = page.getByRole("dialog", { name: t("deployments.form.title") });
    const service = dialog.getByLabel(t("deployments.form.service"));
    const version = dialog.getByLabel(t("deployments.form.version"));
    const environment = dialog.getByLabel(t("deployments.environment"));
    const save = dialog.getByRole("button", { name: t("deployments.form.save"), exact: true });
    const ci = page.getByRole("region", { name: t("deployments.ci.title") });
    const command = ci.locator("pre");
    const copy = ci.getByRole("button", { name: t("deployments.ci.copy"), exact: true });

    await step("why", add, 5_000);
    await add.click();

    await step("form", service, 900);
    await type(service, SERVICE);
    await point(version);
    await type(version, "v2.4.0");
    await point(environment);
    await environment.selectOption("PRODUCTION");
    await pause(1_600);

    await step("save", save, 2_000);
    await save.click();
    await expect(dialog).toBeHidden();
    await expect(records).toHaveCount(3);
    const added = records.filter({ hasText: "v2.4.0" });
    await centre(added);
    await point(added);
    await pause(1_800);
    await point(added.getByRole("link", { name: t("deployments.viewLogs") }));
    await pause(1_800);

    await expect(command).toContainText(PUBLIC_API_ADDRESS);
    await centre(ci);
    await step("ci", command, 2_800);
    await expect(page.locator("main")).not.toContainText(/localhost|127\.0\.0\.1/);
    await point(copy);
    await pause(900);
    await copy.click();
    await pause(600);
  },
});
