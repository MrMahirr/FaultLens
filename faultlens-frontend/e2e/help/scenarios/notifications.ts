/** What the notification scenarios share: the page, a channel card and a mocked save and test. */
import { expect, type Page } from "@playwright/test";
import type { ProvisionedUser } from "../../helpers/api";
import { answerChanged, answerWith, type HelpMocks } from "../mocks";
import type { Translator } from "../recorder";

type Channel = "email" | "slack" | "webhook";

export function notificationsUi(page: Page, t: Translator, channel: Channel) {
  const title = t(`settings.notifications.${channel}.title`);
  const card = page.getByRole("region", { name: title, exact: true });
  return {
    card,
    toggle: card.getByRole("switch", { name: title, exact: true }),
    test: card.getByRole("button", {
      name: t(`settings.notifications.${channel}.test`),
      exact: true,
    }),
    save: page.getByRole("button", { name: t("settings.saveChanges"), exact: true }),
  };
}

/** The account page belongs to the person, not to a project: opened directly. */
export async function openNotifications(
  page: Page,
  _user: ProvisionedUser,
  t: Translator,
): Promise<void> {
  await page.goto("/account?tab=notifications");
  await expect(notificationsUi(page, t, "email").toggle).toBeVisible();
}

/** The fields of NotificationSettingsResponse that a save changes. */
interface NotificationSettings {
  slack_webhook: string | null;
  webhook_url: string | null;
}

/**
 * Keeps saving and testing a channel inside the browser: the invented address is never stored and
 * the backend never gets a chance to send to it.
 */
export async function mockChannel(mocks: HelpMocks, channel: "slack" | "webhook"): Promise<void> {
  const settings = /\/api\/v1\/settings\/notifications$/;
  let current: NotificationSettings;
  let saved = false;
  // After a save the stored row is out of date: the page must keep what it saved.
  await mocks.on("GET", settings, (route) =>
    saved
      ? answerWith(route, current)
      : answerChanged<NotificationSettings>(route, (data) => {
          current = data;
        }),
  );
  await mocks.on("PUT", settings, (route) => {
    const sent = route.request().postDataJSON() as NotificationSettings;
    saved = true;
    // As on the backend, an absent address keeps the stored one.
    current = {
      ...current,
      ...sent,
      slack_webhook: sent.slack_webhook ?? current.slack_webhook,
      webhook_url: sent.webhook_url ?? current.webhook_url,
    };
    return answerWith(route, current);
  });
  await mocks.on("POST", new RegExp(`/api/v1/settings/notifications/test/${channel}$`), (route) =>
    answerWith(route, null),
  );
}
