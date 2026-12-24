import { expect } from "@playwright/test";
import { captureHelp } from "../recorder";
import { ANALYSES_PATH, createShop, projectUrl, waitForCount, type ShopRecord } from "./shop";

/** The page's four panels only fit one frame at a desktop size, in the same shape as 960x600. */
const FRAME = { width: 1440, height: 900 };

const RECORDS: Record<string, ShopRecord[]> = {
  "web-api": [
    { message: "GET /products 200 in 34 ms", severity: "INFO" },
    { message: "GET /cart 200 in 18 ms", severity: "INFO" },
    { message: "Search index refreshed", severity: "DEBUG" },
    { message: "Slow query on the product search: 1800 ms", severity: "WARN" },
    { message: "Connection refused while calling the stock service", severity: "ERROR" },
  ],
  checkout: [
    { message: "Order 10481 placed", severity: "INFO" },
    { message: "Payment retry scheduled for order 10479", severity: "WARN" },
    { message: "Payment provider is responding slowly", severity: "WARN" },
    { message: "Payment capture failed: the gateway returned 502", severity: "ERROR" },
    { message: "Connection pool exhausted while saving an order", severity: "CRITICAL" },
  ],
};

captureHelp("dashboard", {
  async setup({ api, locale }) {
    const shop = await createShop(api, locale, Object.keys(RECORDS));
    for (const [service, records] of Object.entries(RECORDS)) await shop.send(service, records);
    await waitForCount(api, shop.user, ANALYSES_PATH, 3);
    // "Last log" is written in batches, a few seconds after the records arrive.
    await expect
      .poll(
        async () => {
          const res = await api.rawGet("/sources", shop.user.token, shop.user.project.id);
          const body = (await res.json()) as { data: Array<{ last_seen_at: string | null }> };
          return body.data.every((source) => source.last_seen_at);
        },
        { timeout: 30_000 },
      )
      .toBe(true);
    return shop.user;
  },

  async prepare({ mocks }) {
    // Errors raise analysis alarms; their toasts would cover the figures.
    await mocks.silence(/\/ws\/logs$/);
  },

  async open(page, user, t) {
    await page.setViewportSize(FRAME);
    await page.goto(projectUrl(user, "dashboard"));
    await expect(page.getByRole("region", { name: t("dashboard.health.title") })).toBeVisible();
    await expect(page.getByRole("region", { name: t("dashboard.feed.title") })).toContainText(
      "gateway",
    );
    // Both shop services are sending, so both HTTP sources have to read as connected.
    await expect(page.getByText("2/2", { exact: true })).toBeVisible();
    const connected = `${t("sources.types.HTTP")} · ${t("dashboard.health.status.CONNECTED")}`;
    await expect(page.getByText(connected, { exact: true })).toHaveCount(2);
  },

  async run({ page, t, mark }) {
    const region = (name: "severity" | "feed" | "health") =>
      page.getByRole("region", { name: t(`dashboard.${name}.title`) });
    const stats = page.getByText(t("dashboard.stats.errors"), { exact: true });
    // The grid of the four cards has no name of its own.
    await mark("stats", stats.locator("xpath=ancestor::div[contains(@class,'grid')][1]"));
    await mark("severity", region("severity"));
    await mark("feed", region("feed"));
    // The card stretches past the frame to match its neighbour: ring the sources themselves.
    await mark("health", region("health").getByRole("list"));
  },
});
