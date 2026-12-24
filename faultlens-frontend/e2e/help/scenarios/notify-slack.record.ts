import { expect } from "@playwright/test";
import { recordHelp } from "../recorder";
import { createDemoUser } from "./demo";
import { mockChannel, notificationsUi, openNotifications } from "./notifications";
import { centre } from "./scroll";

/** An invented Incoming Webhook, assembled from parts so that no scanner takes it for a real one. */
const SLACK_URL = [
  "https://hooks.slack.com",
  "services",
  "T00000000",
  "B00000000",
  "EXAMPLE".repeat(3),
].join("/");

recordHelp("notify-slack", {
  setup: ({ api, locale }) =>
    createDemoUser(api, locale, { prefix: "deniz", emailDomain: "example.com" }),

  prepare: ({ mocks }) => mockChannel(mocks, "slack"),

  open: openNotifications,

  async run({ page, t, step, pause }) {
    const ui = notificationsUi(page, t, "slack");
    const url = ui.card.getByLabel(t("settings.notifications.slack.url"));

    await step("slack", ui.card, 5_500);

    await step("toggle", ui.toggle);
    await pause(900);
    await ui.toggle.click();
    await expect(url).toBeVisible();
    await pause(3_200);

    await centre(url);
    await step("url", url, 2_200);
    // Pasted, as a person would with an address copied from Slack.
    await url.fill(SLACK_URL);
    await pause(3_500);

    await step("save", ui.save, 1_100);
    await ui.save.click();
    await expect(page.getByText(t("settings.notifications.saved"))).toBeVisible();

    // The toast of the save sits where the test button will be.
    await expect(page.getByText(t("settings.notifications.saved"))).toBeHidden();
    await centre(ui.test);
    await step("test", ui.test, 1_600);
    await ui.test.click();
    await expect(page.getByText(t("settings.notifications.slack.testSent"))).toBeVisible();
    await pause(1_200);
  },
});
