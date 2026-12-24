import { expect } from "@playwright/test";
import { captureHelp } from "../recorder";
import {
  ANALYSES_PATH,
  createShop,
  projectUrl,
  showAnalysesInEnglish,
  waitForCount,
  type ShopRecord,
} from "./shop";

/** Oldest first: the list shows the last one on top. */
const ERRORS: Array<[string, ShopRecord]> = [
  ["web-api", { message: "Connection refused while calling the stock service", severity: "ERROR" }],
  ["web-api", { message: "Discount code could not be applied to the cart", severity: "ERROR" }],
  ["checkout", { message: "Connection pool exhausted while saving an order", severity: "ERROR" }],
];

captureHelp("analyses", {
  async setup({ api, locale }) {
    const shop = await createShop(api, locale, ["checkout", "web-api"]);
    for (const [index, [service, record]] of ERRORS.entries()) {
      await shop.send(service, [record]);
      await waitForCount(api, shop.user, ANALYSES_PATH, index + 1);
    }
    return shop.user;
  },

  async prepare({ mocks, locale }) {
    // Errors raise analysis alarms; their toasts would cover the cards.
    await mocks.silence(/\/ws\/logs$/);
    await showAnalysesInEnglish(mocks, locale, /\/api\/v1\/analyses$/);
  },

  async open(page, user, t) {
    await page.goto(projectUrl(user, "analyses"));
    await expect(page.getByRole("list", { name: t("analyses.list") })).toBeVisible();
    await expect(page.getByRole("article")).toHaveCount(ERRORS.length);
  },

  async run({ page, t, mark }) {
    const cards = page.getByRole("article");
    // Three whole cards in the frame, so that the numbers read from top to bottom.
    await cards.nth(2).evaluate((card) => card.scrollIntoView({ block: "end" }));
    await mark("what", cards.nth(0));
    await mark("confidence", cards.nth(1).getByRole("meter").locator(".."));
    // The suggestion itself is in the dialog this button opens.
    await mark(
      "suggestion",
      cards.nth(1).getByRole("button", { name: t("analyses.details"), exact: true }),
    );
    await mark(
      "again",
      cards.nth(2).getByRole("button", { name: t("analyses.reanalyze"), exact: true }),
    );
  },
});
