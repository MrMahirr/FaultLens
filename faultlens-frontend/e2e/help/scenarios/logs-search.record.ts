import { expect } from "@playwright/test";
import { recordHelp } from "../recorder";
import {
  ANALYSES_PATH,
  GROUPS_PATH,
  createShop,
  projectUrl,
  showAnalysesInEnglish,
  waitForCount,
  type Shop,
  type ShopRecord,
} from "./shop";

const DECLINED: ShopRecord = {
  message: "Payment declined by the bank for order 10482",
  severity: "ERROR",
};

let shop: Shop;

recordHelp("logs-search", {
  async setup({ api, locale }) {
    shop = await createShop(api, locale, ["web-api", "checkout"]);
    await shop.send("web-api", [
      { message: "GET /products?page=2 200 in 34 ms", severity: "INFO" },
      { message: "Payment page rendered in 120 ms", severity: "INFO" },
      { message: "Slow query on the product search: 1800 ms", severity: "WARN" },
    ]);
    await shop.send("checkout", [
      { message: "Order 10481 placed, payment captured", severity: "INFO" },
      { message: "Payment retry scheduled for order 10479", severity: "WARN" },
      DECLINED,
      { message: "Cart 5521 updated: 3 items", severity: "INFO" },
    ]);
    // Analysed before the page opens, so the same error sent live raises no new alarm.
    await waitForCount(api, shop.user, GROUPS_PATH, 7);
    await waitForCount(api, shop.user, ANALYSES_PATH, 1);
    return shop.user;
  },

  prepare: ({ mocks, locale }) => showAnalysesInEnglish(mocks, locale, /\/api\/v1\/logs\/\d+$/),

  async open(page, user) {
    await page.goto(projectUrl(user, "logs"));
    await expect(page.getByRole("row").filter({ hasText: DECLINED.message })).toBeVisible();
  },

  async run({ page, t, step, point, type, pause }) {
    const search = page.getByRole("searchbox");
    const severities = page.getByRole("group", { name: t("logs.severity") });
    const source = page.getByLabel(t("logs.source"), { exact: true });
    const rows = page.getByRole("table", { name: t("logs.table") }).getByRole("row");
    const declined = rows.filter({ hasText: DECLINED.message });
    const dialog = page.getByRole("dialog", { name: t("logs.detail.title") });
    const live = page.getByRole("button", { name: t("logs.resume"), exact: true });

    await step("text", search);
    await type(search, "payment");
    await expect(rows.filter({ hasText: "Cart 5521" })).toHaveCount(0);
    await pause(2_200);

    const range = page.getByLabel(t("logs.range"), { exact: true });
    await step("narrow", range, 900);
    await range.selectOption("7d");
    await pause(900);
    await point(source);
    const checkout = await source.locator("option", { hasText: "checkout" }).getAttribute("value");
    await source.selectOption(checkout!);
    await pause(900);
    await point(severities);
    await pause(500);
    await severities.getByRole("button", { name: "ERROR" }).click();
    await expect(rows).toHaveCount(2);
    await pause(1_200);

    await step("detail", declined, 900);
    await declined.click();
    await expect(dialog).toBeVisible();
    // The message with its heading.
    await point(dialog.getByText(DECLINED.message, { exact: true }).locator(".."));
    await pause(1_800);
    const context = dialog.getByRole("tab", { name: t("logs.detail.tabs.context") });
    await point(context);
    await pause(400);
    await context.click();
    await pause(1_100);
    await dialog.getByRole("button", { name: t("logs.detail.close"), exact: true }).click();
    await expect(dialog).toBeHidden();

    await step("live", live);
    const socket = page.waitForEvent("websocket", (ws) => ws.url().includes("/ws/logs"));
    await live.click();
    await socket;
    await expect(page.getByText(t("logs.liveSummary", { count: 0 }))).toBeVisible();
    // Also in dry runs: a record sent before the subscription is never delivered.
    await page.waitForTimeout(1_200);
    await shop.send("checkout", [DECLINED]);
    await expect(declined).toHaveCount(2);
    await point(declined.first());
    await pause(1_700);
    await point(page.getByRole("button", { name: t("logs.pause"), exact: true }));
  },
});
