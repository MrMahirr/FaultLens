import { randomBytes } from "node:crypto";
import { expect } from "@playwright/test";
import type { Locale } from "../../../i18n/config";
import { captureHelp } from "../recorder";
import { createDemoUser } from "./demo";
import { membersUi, openMembers } from "./members";

const SECOND_PROJECT: Record<Locale, string> = { tr: "Mobil Uygulama", en: "Mobile App" };

let member = "";

captureHelp("member-roles", {
  async setup({ api, locale }) {
    const user = await createDemoUser(api, locale, {
      prefix: "deniz",
      accountType: "COMPANY",
      emailDomain: "example.com",
    });
    const second = await api.createProject(user.token, user.workspace.id, SECOND_PROJECT[locale]);
    // Usernames are unique on the whole installation.
    member = `mert.${randomBytes(3).toString("hex")}`;
    await api.createStaff(user.token, user.workspace.id, {
      username: member,
      temporaryPassword: ["E2e", "Temp", "2026!"].join("-"),
      role: "MEMBER",
      projectRoles: [
        { project_id: user.project.id, role: "EDITOR" },
        { project_id: second.id, role: "VIEWER" },
      ],
    });
    return { ...user, workspace: { ...user.workspace, projects: [user.project, second] } };
  },

  async open(page, user, t) {
    await openMembers(page, user, t);
    await page.getByRole("button", { name: t("members.list.menu", { name: member }) }).click();
    await page.getByRole("menuitem", { name: t("members.menu.edit") }).click();
    await expect(
      page.getByRole("dialog", { name: t("members.edit.title", { name: member }) }),
    ).toBeVisible();
  },

  async run({ page, t, user, mark }) {
    const dialog = page.getByRole("dialog", { name: t("members.edit.title", { name: member }) });
    const [first, second] = user.workspace.projects.map((project) =>
      membersUi(dialog, t, project.name),
    );
    await mark("workspace", first.role);
    await mark("project", first.access);
    await mark("least", second.access);
  },
});
