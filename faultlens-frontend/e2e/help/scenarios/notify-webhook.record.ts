import { expect } from "@playwright/test";
import { recordHelp } from "../recorder";
import { createDemoUser } from "./demo";
import { mockChannel, notificationsUi, openNotifications } from "./notifications";
import { centre } from "./scroll";

/** An invented endpoint on an example domain. */
const WEBHOOK_URL = ["https://hooks.example.com", "faultlens", "alarms"].join("/");

recordHelp("notify-webhook", {
  setup: ({ api, locale }) =>
    createDemoUser(api, locale, { prefix: "deniz", emailDomain: "example.com" }),

  prepare: ({ mocks }) => mockChannel(mocks, "webhook"),

  open: openNotifications,

  async run({ page, t, step, type, pause }) {
    const ui = notificationsUi(page, t, "webhook");
    const url = ui.card.getByLabel(t("settings.notifications.webhook.url"));

    await step("endpoint", ui.card, 5_500);

    await step("toggle", ui.toggle);
    await pause(900);
    await ui.toggle.click();
    await expect(url).toBeVisible();
    await pause(3_200);

    await centre(url);
    await step("url", url, 1_200);
    await type(url, WEBHOOK_URL);
    await pause(800);

    await step("save", ui.save, 1_100);
    await ui.save.click();
    await expect(page.getByText(t("settings.notifications.saved"))).toBeVisible();

    // The toast of the save sits where the test button will be.
    await expect(page.getByText(t("settings.notifications.saved"))).toBeHidden();
    await centre(ui.test);
    await step("test", ui.test, 1_600);
    await ui.test.click();
    await expect(page.getByText(t("settings.notifications.webhook.testSent"))).toBeVisible();
    await pause(1_200);
  },
});
