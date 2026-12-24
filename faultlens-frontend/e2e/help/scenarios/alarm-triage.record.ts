import { expect } from "@playwright/test";
import type { Locale } from "../../../i18n/config";
import { recordHelp } from "../recorder";
import { GROUPS_PATH, createShop, navigation, projectUrl, waitForCount } from "./shop";

const RULE_NAME: Record<Locale, string> = {
  tr: "Ödeme servisinde yeni uyarı",
  en: "New payment warning",
};

// A warning, not an error: errors are also analysed, which raises a second alarm of its own.
const MESSAGE = "Payment provider is responding slowly: POST /v1/charges took 4200 ms";

recordHelp("alarm-triage", {
  async setup({ api, locale }) {
    const shop = await createShop(api, locale, ["checkout"]);
    const { user } = shop;
    await api.createRule(user.token, user.project.id, {
      name: RULE_NAME[locale],
      type: "NEW_GROUP",
      severity: "WARN",
      channels: ["IN_APP"],
      enabled: true,
    });
    await shop.send("checkout", [{ message: MESSAGE, severity: "WARN" }]);
    await waitForCount(api, user, GROUPS_PATH, 1);
    await waitForCount(api, user, "/alarms?page=0&size=20", 1);
    return user;
  },

  async open(page, user, t) {
    await page.goto(projectUrl(user, "alarms"));
    await expect(page.getByRole("button", { name: t("alarms.list.acknowledge") })).toBeVisible();
  },

  async run({ page, locale, t, step, point, type, pause }) {
    const nav = navigation(page, t);
    const row = page.getByRole("row").filter({ hasText: RULE_NAME[locale] });
    const ack = row.getByRole("button", { name: t("alarms.list.acknowledge"), exact: true });
    const resolve = row.getByRole("button", { name: t("alarms.list.resolve"), exact: true });
    const status = (name: "ACKNOWLEDGED" | "RESOLVED") =>
      row.getByText(t(`alarms.status.${name}`), { exact: true });
    const dialog = page.getByRole("dialog", { name: RULE_NAME[locale] });

    // On the name: resting on the row would put the pointer on the delete button.
    const name = row.getByText(RULE_NAME[locale]);
    await step("read", name, 300);
    await point(row);
    await pause(1_500);
    await name.click();
    await point(dialog);
    await pause(4_000);
    await page.keyboard.press("Escape");
    await expect(dialog).toBeHidden();

    await step("ack", ack, 900);
    await ack.click();
    await expect(status("ACKNOWLEDGED")).toBeVisible();
    await point(status("ACKNOWLEDGED"));
    await pause(4_500);

    await step("fix", nav.menu, 100);
    await nav.menu.click();
    await nav.link("logs").click();
    const search = page.getByRole("searchbox");
    await point(search);
    // The filtered list replaces the row: a ring put on the old one would fade out.
    const filtered = page.waitForResponse((response) => /=slow(&|$)/.test(response.url()));
    await type(search, "slow");
    await filtered;
    const entry = page.getByRole("row").filter({ hasText: MESSAGE });
    await expect(entry).toBeVisible();
    await point(entry);
    // Long enough for the ring to arrive before the drawer covers the row.
    await pause(300);
    await entry.click();
    const details = page.getByRole("dialog", { name: t("logs.detail.title") });
    await point(details);
    await pause(250);

    const close = details.getByRole("button", { name: t("logs.detail.close"), exact: true });
    await close.click();
    await expect(details).toBeHidden();
    // Back to the alarms without the ring: the step's text is about the entry just read.
    await nav.menu.click();
    await nav.link("alarms").click();
    await expect(status("ACKNOWLEDGED")).toBeVisible();

    await step("resolve", resolve, 3_800);
    await resolve.click();
    await expect(status("RESOLVED")).toBeVisible();
    await point(status("RESOLVED"));
  },
});
