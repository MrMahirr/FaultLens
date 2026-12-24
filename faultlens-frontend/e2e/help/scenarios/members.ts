/** What the member scenarios share: the members page and the fields its dialogs have in common. */
import { expect, type Locator, type Page } from "@playwright/test";
import type { ProvisionedUser } from "../../helpers/api";
import type { Translator } from "../recorder";

export function membersUi(dialog: Locator, t: Translator, project: string) {
  return {
    role: dialog.getByLabel(t("members.roleField"), { exact: true }),
    access: dialog.getByLabel(t("members.access.rowLabel", { project }), { exact: true }),
  };
}

export async function openMembers(page: Page, user: ProvisionedUser, t: Translator): Promise<void> {
  await page.goto(`/w/${user.workspace.slug}/settings/members`);
  await expect(page.getByRole("table", { name: t("members.list.label") })).toBeVisible();
}
