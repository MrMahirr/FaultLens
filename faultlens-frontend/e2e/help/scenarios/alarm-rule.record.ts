import { expect } from "@playwright/test";
import type { Locale } from "../../../i18n/config";
import { recordHelp } from "../recorder";

/** Everything visible on screen: invented names only, no real person, address or key. */
const DEMO: Record<Locale, Record<"workspace" | "project" | "source" | "rule", string>> = {
  tr: {
    workspace: "Demo Mağaza",
    project: "Web Sitesi",
    source: "web-api",
    rule: "Ödeme servisinde yeni hata",
  },
  en: {
    workspace: "Demo Store",
    project: "Website",
    source: "web-api",
    rule: "New payment service error",
  },
};

recordHelp("alarm-rule", {
  async setup({ api, locale }) {
    const user = await api.registerAndVerifyUser({
      prefix: "demo",
      workspaceName: DEMO[locale].workspace,
      locale,
    });
    // The default project is named in Turkish for every language.
    const project = await api.renameProject(user.token, user.project.id, DEMO[locale].project);
    await api.createHttpSource(user.token, project.id, DEMO[locale].source);
    return { ...user, project };
  },

  async open(page, user, t) {
    await page.goto(`/w/${user.workspace.slug}/p/${user.project.slug}/alarms`);
    await page.getByRole("tab", { name: t("alarms.tabs.rules") }).click();
    await expect(page.getByText(t("alarms.rules.empty"))).toBeVisible();
  },

  async run({ page, locale, t, step, point, type, pause }) {
    const { rule } = DEMO[locale];
    const newRule = page.getByRole("button", { name: t("alarms.newRule"), exact: true });
    const dialog = page.getByRole("dialog", { name: t("alarms.form.title") });
    const name = dialog.getByLabel(t("alarms.form.name"));
    const ruleType = dialog.getByLabel(t("alarms.form.type"));
    const severity = dialog.getByLabel(t("alarms.form.severity"));
    const channels = dialog.getByRole("group", { name: t("alarms.form.channels") });
    const inApp = channels.getByLabel(t("alarms.channel.IN_APP"));
    const cooldown = dialog.getByLabel(t("alarms.form.cooldown"));
    const condition = dialog.getByTestId("rule-preview");
    const submit = dialog.getByRole("button", { name: t("alarms.form.submit") });

    await step("open", newRule);
    await newRule.click();
    await point(name);
    await type(name, rule);
    await pause(900);

    await step("type", ruleType);
    await ruleType.selectOption("NEW_GROUP");
    await pause();

    await step("condition", severity);
    await severity.selectOption("ERROR");
    await pause();

    await step("channels", channels);
    await expect(inApp).toBeChecked();
    await pause();

    await step("cooldown", cooldown);
    await pause();

    await step("save", condition);
    await pause(900);
    await point(submit);
    await pause(900);
    await submit.click();
    await expect(dialog).toBeHidden();

    const row = page.getByRole("row").filter({ hasText: rule });
    await expect(row).toBeVisible();
    // The confirmation toast sits at the foot of the list; ring the rule once it has left.
    await expect(page.getByText(t("alarms.toast.created"))).toBeHidden();
    await point(row);
  },
});
