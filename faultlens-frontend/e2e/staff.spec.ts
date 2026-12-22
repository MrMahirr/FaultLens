import { expect, openFreshPage, requireStackCapability, signInViaUi, test } from "./fixtures";
import { uniqueTag } from "./helpers/env";

test.describe("Company staff account lifecycle", () => {
  test("company owner creates staff, staff signs in and sees only company workspace, owner resets and removes staff", async ({
    page,
    browser,
    api,
  }) => {
    const config = await api.getAuthConfig();
    requireStackCapability(
      config.registration_enabled,
      "REGISTRATION_ENABLED is false on this stack",
    );

    const owner = await api.registerAndVerifyUser({
      prefix: "owner",
      accountType: "COMPANY",
      workspaceName: `Acme Staff ${uniqueTag("co")}`,
    });
    const staffUsername = uniqueTag("staff");
    const staffPermanentPassword = "StaffNewPass!2026";
    const staffAfterResetPassword = "StaffResetPass!2026";

    // Owner signs in and opens Members settings of the company workspace.
    await signInViaUi(page, owner.username, owner.password);
    await page.waitForURL(/\/w\/[^/]+\/p\/[^/]+\/dashboard$/);

    await page.goto(`/w/${encodeURIComponent(owner.workspace.slug)}/settings/members`);
    await expect(page.getByRole("heading", { name: "Members" })).toBeVisible();

    // 1. Create a staff account with VIEWER access to the default project.
    await page.getByRole("button", { name: "Add staff" }).click();
    const createDialog = page.getByRole("dialog", { name: "Add a staff account" });
    await expect(createDialog).toBeVisible();

    await createDialog.getByLabel("Username").fill(staffUsername);
    await createDialog.getByLabel("Workspace role").selectOption("MEMBER");
    await createDialog.getByLabel(`Access to ${owner.project.name}`).selectOption("VIEWER");
    await createDialog.getByRole("button", { name: "Open the account" }).click();

    // Once the account is open the same dialog is renamed after the new account.
    const readyDialog = page.getByRole("dialog", {
      name: `The account for ${staffUsername} is ready`,
    });
    const tempPasswordEl = readyDialog.getByTestId("temporary-password");
    await expect(tempPasswordEl).toBeVisible();
    const firstTempPassword = (await tempPasswordEl.textContent())?.trim() ?? "";
    expect(firstTempPassword.length).toBeGreaterThanOrEqual(8);

    await readyDialog.getByRole("button", { name: "I have the password, close" }).click();
    await expect(readyDialog).toBeHidden();
    await expect(page.getByRole("table", { name: "Workspace members" })).toContainText(
      staffUsername,
    );

    // 2. Staff signs in with temporary password, must change it, and sees ONLY the company workspace.
    const staffSession = await openFreshPage(browser);
    try {
      await signInViaUi(staffSession.page, staffUsername, firstTempPassword);
      await staffSession.page.waitForURL(/\/change-password$/);

      await staffSession.page
        .getByLabel("Current password", { exact: true })
        .fill(firstTempPassword);
      await staffSession.page
        .getByLabel("New password", { exact: true })
        .fill(staffPermanentPassword);
      await staffSession.page
        .getByLabel("New password (again)", { exact: true })
        .fill(staffPermanentPassword);
      await staffSession.page.getByRole("button", { name: "Change password" }).click();

      await staffSession.page.waitForURL(
        new RegExp(`/w/${owner.workspace.slug}/p/${owner.project.slug}/dashboard$`),
      );

      // Workspace switcher shows only the single company workspace.
      const staffSwitcher = staffSession.page.getByRole("button", { name: /^Workspace:/ });
      await expect(staffSwitcher).toContainText(owner.workspace.name);
      await staffSwitcher.click();
      const options = staffSession.page.getByRole("option");
      await expect(options).toHaveCount(1);
      await expect(options.first()).toContainText(owner.workspace.name);
    } finally {
      await staffSession.context.close();
    }

    // 3. Owner resets the staff member's password.
    await page.getByRole("button", { name: `Actions for ${staffUsername}` }).click();
    await page.getByRole("menuitem", { name: "Reset password" }).click();

    const resetDialog = page.getByRole("dialog", {
      name: `Reset the password of ${staffUsername}`,
    });
    await expect(resetDialog).toBeVisible();
    await resetDialog.getByRole("button", { name: "Reset password" }).click();

    const resetReadyDialog = page.getByRole("dialog", {
      name: `The new password for ${staffUsername} is ready`,
    });
    const secondTempEl = resetReadyDialog.getByTestId("temporary-password");
    await expect(secondTempEl).toBeVisible();
    const secondTempPassword = (await secondTempEl.textContent())?.trim() ?? "";
    expect(secondTempPassword).not.toBe("");
    expect(secondTempPassword).not.toBe(firstTempPassword);
    await resetReadyDialog.getByRole("button", { name: "I have the password, close" }).click();

    // Old password no longer works; new temporary password forces another password change.
    const oldLoginRes = await api.login(staffUsername, staffPermanentPassword);
    expect(oldLoginRes.status()).toBe(401);

    const resetSession = await openFreshPage(browser);
    try {
      await signInViaUi(resetSession.page, staffUsername, secondTempPassword);
      await resetSession.page.waitForURL(/\/change-password$/);
      await resetSession.page
        .getByLabel("Current password", { exact: true })
        .fill(secondTempPassword);
      await resetSession.page
        .getByLabel("New password", { exact: true })
        .fill(staffAfterResetPassword);
      await resetSession.page
        .getByLabel("New password (again)", { exact: true })
        .fill(staffAfterResetPassword);
      await resetSession.page.getByRole("button", { name: "Change password" }).click();
      await resetSession.page.waitForURL(
        new RegExp(`/w/${owner.workspace.slug}/p/${owner.project.slug}/dashboard$`),
      );
    } finally {
      await resetSession.context.close();
    }

    // 4. Owner closes and removes the staff account.
    await page.getByRole("button", { name: `Actions for ${staffUsername}` }).click();
    await page.getByRole("menuitem", { name: "Close account and remove" }).click();

    const removeDialog = page.getByRole("alertdialog", {
      name: `Close the account of ${staffUsername}?`,
    });
    await expect(removeDialog).toBeVisible();
    await removeDialog.getByLabel(/Type the username to confirm/).fill(staffUsername);
    await removeDialog.getByRole("button", { name: "Close account and remove" }).click();

    await expect(removeDialog).toBeHidden();
    await expect(page.getByRole("table", { name: "Workspace members" })).not.toContainText(
      staffUsername,
    );

    const removedLoginRes = await api.login(staffUsername, staffAfterResetPassword);
    expect(removedLoginRes.status()).toBe(401);
  });
});
