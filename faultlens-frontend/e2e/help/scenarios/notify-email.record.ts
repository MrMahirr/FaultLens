import { captureHelp } from "../recorder";
import { createDemoUser } from "./demo";
import { notificationsUi, openNotifications } from "./notifications";

captureHelp("notify-email", {
  setup: ({ api, locale }) =>
    createDemoUser(api, locale, { prefix: "deniz", emailDomain: "example.com" }),

  open: openNotifications,

  async run({ page, t, user, mark }) {
    const ui = notificationsUi(page, t, "email");
    // The address is added and confirmed in the Account section; this card shows the outcome.
    await mark("address", page.getByRole("link", { name: t("account.tabs.account"), exact: true }));
    await mark("verify", ui.card.locator("p").filter({ hasText: user.email }));
    await mark("toggle", ui.toggle);
    await mark("test", ui.test);
  },
});
