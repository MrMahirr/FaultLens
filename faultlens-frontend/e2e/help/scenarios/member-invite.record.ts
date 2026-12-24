import { randomBytes } from "node:crypto";
import { expect } from "@playwright/test";
import { recordHelp } from "../recorder";
import { createDemoUser } from "./demo";
import { membersUi, openMembers } from "./members";
import { centre } from "./scroll";

recordHelp("member-invite", {
  setup: ({ api, locale }) =>
    createDemoUser(api, locale, {
      prefix: "deniz",
      accountType: "COMPANY",
      emailDomain: "example.com",
    }),

  open: openMembers,

  async run({ page, t, user, step, point, type, pause }) {
    // Invented; the mail stays in the stack's mail catcher. The backend limits mails per address
    // and day, so every take invites someone new.
    const invited = `elif.${randomBytes(3).toString("hex")}@example.com`;
    const open = page.getByRole("button", { name: t("members.actions.invite"), exact: true });
    const dialog = page.getByRole("dialog", { name: t("members.invite.title") });
    const email = dialog.getByLabel(t("members.invite.email"));
    const { role, access } = membersUi(dialog, t, user.project.name);
    const send = dialog.getByRole("button", { name: t("members.invite.submit"), exact: true });

    await step("open", open, 4_200);
    await open.click();

    await step("email", email);
    await type(email, invited);
    await pause(2_800);

    await step("role", role, 2_500);
    await point(access);
    await pause(900);
    await access.selectOption("EDITOR");
    await pause(2_500);

    const language = dialog.getByLabel(t("members.invite.locale"), { exact: true });
    await centre(language);
    await step("send", language, 1_300);
    await point(send);
    await pause(600);
    await send.click();
    await expect(dialog).toBeHidden();
    const tab = page.getByRole("link", { name: t("workspaces.settings.tabs.invitations") });
    await point(tab);
    await pause(500);
    await tab.click();
    const pending = page.getByRole("row").filter({ hasText: invited });
    await expect(pending).toBeVisible();
    await point(pending);
    await pause(900);
  },
});
