import { expect } from "@playwright/test";
import { recordHelp } from "../recorder";
import {
  ANALYSES_PATH,
  GROUPS_PATH,
  createShop,
  navigation,
  projectUrl,
  waitForCount,
  type ShopRecord,
} from "./shop";

const CAPTURE: ShopRecord = {
  message: "Payment capture failed: the gateway returned 502",
  severity: "ERROR",
};
const IMAGE: ShopRecord = {
  message: "Product image is missing from the media storage",
  severity: "ERROR",
};

recordHelp("group-triage", {
  async setup({ api, locale }) {
    const shop = await createShop(api, locale, ["checkout", "web-api"]);
    await shop.send("web-api", [IMAGE, IMAGE, IMAGE]);
    await waitForCount(api, shop.user, GROUPS_PATH, 1);
    await shop.send("checkout", Array<ShopRecord>(14).fill(CAPTURE));
    await waitForCount(api, shop.user, GROUPS_PATH, 2);
    await waitForCount(api, shop.user, ANALYSES_PATH, 2);
    return shop.user;
  },

  async prepare({ mocks }) {
    // Errors raise analysis alarms; their toasts would cover the group actions.
    await mocks.silence(/\/ws\/logs$/);
  },

  async open(page, user) {
    await page.goto(projectUrl(user, "logs"));
    await expect(page.getByRole("row").filter({ hasText: CAPTURE.message }).first()).toBeVisible();
  },

  async run({ page, t, user, step, point, pause }) {
    const button = (name: string) => page.getByRole("button", { name, exact: true });
    const groupRow = (record: ShopRecord) =>
      // The entry list being left has rows with the same text, but no links.
      page.getByRole("row").filter({ hasText: record.message, has: page.getByRole("link") });
    const assignee = page.getByLabel(t("logs.groups.assign.label"), { exact: true });
    const resolve = button(t("logs.groups.actions.resolve"));

    const groups = navigation(page, t).groups;
    await step("what", groups, 900);
    await groups.click();
    await expect(groupRow(CAPTURE)).toBeVisible();
    await point(groupRow(CAPTURE));
    await pause(1_800);
    await groupRow(CAPTURE).getByRole("link").click();
    await expect(assignee).toBeVisible();
    await pause(1_600);

    await step("assign", assignee);
    await assignee.selectOption(user.username);
    await expect(assignee).toHaveValue(user.username);
    await pause(4_600);

    await step("resolve", resolve, 1_200);
    await resolve.click();
    await expect(button(t("logs.groups.actions.reopen"))).toBeVisible();
    const header = page.locator("header.page-head").filter({ hasText: CAPTURE.message });
    await point(header);
    await pause(3_000);

    const back = page.getByRole("link", { name: t("logs.groups.detail.back") });
    await point(back);
    await pause(600);
    await back.click();
    // On the group's own page: in the list the button is beyond the right edge of the frame.
    await expect(groupRow(IMAGE)).toBeVisible();
    await groupRow(IMAGE).getByRole("link").click();
    const ignore = button(t("logs.groups.actions.ignore"));
    await expect(page.getByRole("heading", { name: IMAGE.message })).toBeVisible();

    await step("ignore", ignore, 1_700);
    await ignore.click();
    const period = page.getByRole("menuitem", {
      name: t("logs.groups.actions.ignoreFor.24h"),
    });
    await point(period);
    await pause(2_000);
    await period.click();
    await expect(button(t("logs.groups.actions.reopen"))).toBeVisible();
    await point(page.locator("header.page-head").filter({ hasText: IMAGE.message }));
  },
});
