import { randomBytes } from "node:crypto";
import { expect } from "@playwright/test";
import { recordHelp } from "../recorder";
import { createDemoUser } from "./demo";
import { membersUi, openMembers } from "./members";
import { centre } from "./scroll";
import { SHOWN_PASSWORD, showFakeTemporaryPassword } from "./secrets";

recordHelp("staff-create", {
  setup: ({ api, locale }) =>
    createDemoUser(api, locale, {
      prefix: "deniz",
      accountType: "COMPANY",
      emailDomain: "example.com",
    }),

  async prepare({ context }) {
    await context.grantPermissions(["clipboard-read", "clipboard-write"]);
    await showFakeTemporaryPassword(context);
  },

  open: openMembers,

  async run({ page, t, user, step, point, type, pause }) {
    // Usernames are unique on the whole installation, and every variant opens one.
    const username = `ayse.${randomBytes(3).toString("hex")}`;
    const open = page.getByRole("button", { name: t("members.actions.addStaff"), exact: true });
    const dialog = page.getByRole("dialog", { name: t("members.createStaff.title") });
    const name = dialog.getByLabel(t("members.createStaff.username"), { exact: true });
    const { role, access } = membersUi(dialog, t, user.project.name);
    const submit = dialog.getByRole("button", {
      name: t("members.createStaff.submit"),
      exact: true,
    });
    const ready = page.getByRole("dialog", {
      name: t("members.password.readyTitle", { name: username }),
    });

    await step("open", open, 4_200);
    await open.click();

    await step("username", name);
    await type(name, username);
    await pause(3_200);

    await centre(access);
    await step("access", role, 2_500);
    await point(access);
    await pause(900);
    await access.selectOption("VIEWER");
    await pause(2_500);

    await step("password", submit, 800);
    await submit.click();
    const password = ready.getByTestId("temporary-password");
    await expect(password).toHaveText(SHOWN_PASSWORD);
    await point(password);
    await pause(700);
    const copy = ready.getByRole("button", { name: t("members.password.copy"), exact: true });
    await point(copy);
    await pause(500);
    await copy.click();
    await pause(800);
    const done = ready.getByRole("button", { name: t("members.password.done"), exact: true });
    await point(done);
    await pause(400);
    await done.click();
    await expect(ready).toBeHidden();
    const row = page.getByRole("row").filter({ hasText: username });
    await expect(row).toBeVisible();
    await point(row);
  },
});
