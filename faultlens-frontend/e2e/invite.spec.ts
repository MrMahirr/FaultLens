import { expect, openFreshPage, requireStackCapability, signInViaUi, test } from "./fixtures";
import { uniqueTag } from "./helpers/env";

test.describe("Workspace invitations by e-mail", () => {
  test("invites a new user and an existing user, both accept from Mailpit links with their assigned roles", async ({
    page,
    browser,
    api,
    mailpit,
  }) => {
    const config = await api.getAuthConfig();
    requireStackCapability(
      config.registration_enabled,
      "REGISTRATION_ENABLED is false on this stack",
    );

    const owner = await api.registerAndVerifyUser({
      prefix: "invowner",
      accountType: "COMPANY",
      workspaceName: `Invite Co ${uniqueTag("co")}`,
    });

    // Provision an existing verified user who will accept a second invitation as ADMIN.
    const existingUser = await api.registerAndVerifyUser({
      prefix: "invexist",
      accountType: "PERSONAL",
    });

    const newUserTag = uniqueTag("invnew");
    const newUserEmail = `${newUserTag}@e2e.faultlens.test`;
    const newUserPassword = "InvitedPass!2026";

    // Owner signs in and invites the new user through the UI as MEMBER (EDITOR on default project).
    await signInViaUi(page, owner.username, owner.password);
    await page.waitForURL(/\/w\/[^/]+\/p\/[^/]+\/dashboard$/);

    await page.goto(`/w/${encodeURIComponent(owner.workspace.slug)}/settings/members`);
    await expect(page.getByRole("heading", { name: "Members" })).toBeVisible();

    const beforeNewInvite = Date.now();
    await page.getByRole("button", { name: "Invite", exact: true }).click();
    const inviteDialog = page.getByRole("dialog", { name: "Invite by e-mail" });
    await expect(inviteDialog).toBeVisible();

    await inviteDialog.getByLabel("E-mail address").fill(newUserEmail);
    await inviteDialog.getByLabel("Workspace role").selectOption("MEMBER");
    await inviteDialog.getByLabel(`Access to ${owner.project.name}`).selectOption("EDITOR");
    await inviteDialog.getByLabel("Language of the e-mail").selectOption("en");
    await inviteDialog.getByRole("button", { name: "Send invitation" }).click();
    await expect(inviteDialog).toBeHidden();

    // Read the invitation link for the new user from Mailpit and accept by creating an account.
    const newInviteMail = await mailpit.waitForMessage(newUserEmail, {
      contains: "/invite#token=",
      afterMs: beforeNewInvite,
    });
    const newInviteLink = mailpit.extractLink(newInviteMail, "/invite");

    const newUserSession = await openFreshPage(browser);
    try {
      await newUserSession.page.goto(newInviteLink);
      await expect(
        newUserSession.page.getByRole("heading", {
          name: `You are invited to ${owner.workspace.name}`,
        }),
      ).toBeVisible();

      await newUserSession.page.getByLabel("Username").fill(newUserTag);
      await newUserSession.page.getByLabel("Password", { exact: true }).fill(newUserPassword);
      await newUserSession.page
        .getByLabel("Password (again)", { exact: true })
        .fill(newUserPassword);
      await newUserSession.page.getByRole("button", { name: "Create account and join" }).click();

      await newUserSession.page.waitForURL(
        new RegExp(`/w/${owner.workspace.slug}/p/${owner.project.slug}/dashboard$`),
      );

      // Verify MEMBER role in workspace switcher and EDITOR role on project (can see Add source).
      const switcher = newUserSession.page.getByRole("button", { name: /^Workspace:/ });
      await switcher.click();
      const option = newUserSession.page.getByRole("option", {
        name: new RegExp(owner.workspace.name),
      });
      await expect(option).toContainText("Member");

      await newUserSession.page.goto(
        `/w/${encodeURIComponent(owner.workspace.slug)}/p/${encodeURIComponent(owner.project.slug)}/sources`,
      );
      await expect(newUserSession.page.getByRole("button", { name: "New source" })).toBeVisible();
    } finally {
      await newUserSession.context.close();
    }

    // Invite the existing verified user as ADMIN via API, then accept in the browser.
    const beforeExistingInvite = Date.now();
    await api.createInvitation(owner.token, owner.workspace.id, {
      email: existingUser.email,
      role: "ADMIN",
      locale: "en",
    });

    const existingInviteMail = await mailpit.waitForMessage(existingUser.email, {
      contains: "/invite#token=",
      afterMs: beforeExistingInvite,
    });
    const existingInviteLink = mailpit.extractLink(existingInviteMail, "/invite");

    const existingSession = await openFreshPage(browser);
    try {
      await existingSession.page.goto(existingInviteLink);
      await expect(
        existingSession.page.getByRole("heading", {
          name: `You are invited to ${owner.workspace.name}`,
        }),
      ).toBeVisible();
      await expect(
        existingSession.page.getByRole("heading", { name: "Sign in to accept" }),
      ).toBeVisible();

      // Clicking Sign in keeps the invitation token and brings the user back after login.
      await existingSession.page.getByRole("link", { name: "Sign in" }).click();
      await existingSession.page.waitForURL(/\/login$/);
      await existingSession.page.getByLabel("Username or e-mail").fill(existingUser.username);
      await existingSession.page
        .getByLabel("Password", { exact: true })
        .fill(existingUser.password);
      await existingSession.page.getByRole("button", { name: "Sign in" }).click();

      await existingSession.page.waitForURL(/\/invite$/);
      await expect(
        existingSession.page.getByRole("button", { name: "Accept invitation" }),
      ).toBeVisible();
      await existingSession.page.getByRole("button", { name: "Accept invitation" }).click();

      await existingSession.page.waitForURL(
        new RegExp(`/w/${owner.workspace.slug}/p/${owner.project.slug}/dashboard$`),
      );

      // Verify ADMIN role: can open workspace Members settings and sees the invited members table.
      await existingSession.page.goto(
        `/w/${encodeURIComponent(owner.workspace.slug)}/settings/members`,
      );
      const table = existingSession.page.getByRole("table", { name: "Workspace members" });
      await expect(table).toBeVisible();
      const existingUserRow = table.getByRole("row").filter({ hasText: existingUser.username });
      await expect(existingUserRow).toHaveCount(1);
      await expect(existingUserRow.getByRole("cell").nth(1)).toContainText("Admin");

      const newUserRow = table.getByRole("row").filter({ hasText: newUserTag });
      await expect(newUserRow).toHaveCount(1);
      await expect(newUserRow.getByRole("cell").nth(1)).toContainText("Member");
    } finally {
      await existingSession.context.close();
    }
  });
});
