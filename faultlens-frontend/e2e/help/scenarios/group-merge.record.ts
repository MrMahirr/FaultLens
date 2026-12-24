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

const TARGET: ShopRecord = {
  message: "Stripe charge failed: the card was declined",
  severity: "ERROR",
};
const SOURCE: ShopRecord = {
  message: "Payment gateway rejected the card",
  severity: "ERROR",
};

recordHelp("group-merge", {
  async setup({ api, locale }) {
    const shop = await createShop(api, locale, ["checkout"]);
    await shop.send("checkout", Array<ShopRecord>(9).fill(TARGET));
    await waitForCount(api, shop.user, GROUPS_PATH, 1);
    await shop.send("checkout", Array<ShopRecord>(4).fill(SOURCE));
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
    await expect(page.getByRole("row").filter({ hasText: SOURCE.message }).first()).toBeVisible();
  },

  async run({ page, t, step, point, pause }) {
    // The entry list being left has rows with the same text, but no links.
    const row = (record: ShopRecord) =>
      page.getByRole("row").filter({ hasText: record.message, has: page.getByRole("link") });
    const merge = page.getByRole("button", { name: t("logs.groups.merge.action"), exact: true });
    const dialog = page.getByRole("dialog", { name: t("logs.groups.merge.title") });
    const target = dialog.getByLabel(t("logs.groups.merge.target"), { exact: true });
    const confirm = dialog.getByRole("button", {
      name: t("logs.groups.merge.confirm"),
      exact: true,
    });
    const unmerge = page.getByRole("button", {
      name: t("logs.groups.merge.unmerge"),
      exact: true,
    });

    const groups = navigation(page, t).groups;
    await step("when", groups, 700);
    await groups.click();
    await expect(row(SOURCE)).toBeVisible();
    await point(page.getByRole("table"));
    await pause(1_900);
    await row(SOURCE).getByRole("link").click();
    await expect(merge).toBeVisible();
    await point(merge);
    await pause(1_200);
    await merge.click();

    await step("pick", target);
    const value = await target.locator("option", { hasText: TARGET.message }).getAttribute("value");
    await pause(1_600);
    await target.selectOption(value!);
    await pause(3_800);

    await step("confirm", confirm, 4_100);
    await confirm.click();
    await expect(dialog).toBeHidden();
    const banner = page.getByRole("status").filter({ has: unmerge });
    await expect(banner).toBeVisible();
    await point(banner);
    await pause(900);

    const toastUndo = page.getByRole("button", {
      name: t("logs.groups.merge.undo"),
      exact: true,
    });
    await step("undo", toastUndo, 1_500);
    await point(unmerge);
    await pause(900);
    await unmerge.click();
    const question = page.getByRole("alertdialog", {
      name: t("logs.groups.merge.unmergeTitle"),
    });
    const agree = question.getByRole("button", {
      name: t("logs.groups.merge.unmerge"),
      exact: true,
    });
    await point(agree);
    await pause(1_500);
    await agree.click();
    await expect(question).toBeHidden();
    await expect(banner).toBeHidden();
    await point(merge);
  },
});
