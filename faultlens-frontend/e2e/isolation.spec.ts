import { expect, openFreshPage, requireStackCapability, signInViaUi, test } from "./fixtures";
import { E2E_API_URL, uniqueTag } from "./helpers/env";
import { installSecretLeakGuard } from "./helpers/noDataFlash";

test.describe("Tenant isolation and workspace deletion / restore", () => {
  test("isolates cross-workspace URLs with 404 (no data flash) and supports deleting & restoring a workspace", async ({
    page,
    browser,
    api,
    mailpit,
  }) => {
    // Allow extra headroom for Kafka log-group materialization (waitForLogGroup up to 60s).
    test.setTimeout(90_000);

    const config = await api.getAuthConfig();
    requireStackCapability(
      config.registration_enabled,
      "REGISTRATION_ENABLED is false on this stack",
    );

    // User A (outsider) and User B (company workspace owner).
    const userA = await api.registerAndVerifyUser({
      prefix: "isoa",
      accountType: "PERSONAL",
    });
    const secretWsName = `Beta Secret ${uniqueTag("co")}`;
    const userB = await api.registerAndVerifyUser({
      prefix: "isob",
      accountType: "COMPANY",
      workspaceName: secretWsName,
    });

    // Seed B's project with a source, an ingested log group, and an alarm rule.
    const secretSourceName = `Secret Source ${uniqueTag("src")}`;
    const secretLogMessage = `SecretBException: confidential-token-${uniqueTag("log")}`;
    const secretRuleName = `Secret Alarm ${uniqueTag("rule")}`;
    const secretsB = [secretWsName, secretSourceName, secretLogMessage, secretRuleName];

    const sourceB = await api.createHttpSource(userB.token, userB.project.id, secretSourceName);
    const apiKeyB = await api.createIngestApiKey(
      userB.token,
      userB.project.id,
      sourceB.id,
      `ingest-${uniqueTag("k")}`,
    );
    await api.ingestLog(apiKeyB.token, secretLogMessage);
    const groupB = await api.waitForLogGroup(userB.token, userB.project.id, secretLogMessage);
    await api.createAlarmRule(userB.token, userB.project.id, secretRuleName);

    // 1. User A opens B's project, log group, source, and alarm URLs: every one must show "not found"
    //    (never "forbidden") and never reveal B's workspace, source, log, or alarm names in the DOM
    //    (even transiently during hydration/navigation) or in any 2xx JSON API response.
    const sessionA = await openFreshPage(browser);
    const guardA = await installSecretLeakGuard(sessionA.page, secretsB);
    try {
      await signInViaUi(sessionA.page, userA.username, userA.password);
      await sessionA.page.waitForURL(/\/w\/[^/]+\/p\/[^/]+\/dashboard$/);

      const bBase = `/w/${encodeURIComponent(userB.workspace.slug)}/p/${encodeURIComponent(userB.project.slug)}`;
      const forbiddenUrls = [
        `${bBase}/dashboard`,
        `${bBase}/logs/groups/${groupB.id}`,
        `${bBase}/sources`,
        `${bBase}/alarms`,
      ];

      for (const targetUrl of forbiddenUrls) {
        await sessionA.page.goto(targetUrl);
        await expect(
          sessionA.page.getByRole("heading", { name: "Not found or you have no access" }),
        ).toBeVisible();
        await expect(sessionA.page.getByText(/forbidden/i)).toHaveCount(0);
        await guardA.assertNoLeaks(`cross-tenant ${targetUrl}`);
      }

      // Opening B's log group ID inside A's own project URL also returns "not found" (404), no data.
      const crossProjectGroupUrl = `/w/${encodeURIComponent(userA.workspace.slug)}/p/${encodeURIComponent(userA.project.slug)}/logs/groups/${groupB.id}`;
      await sessionA.page.goto(crossProjectGroupUrl);
      await expect(sessionA.page.getByText("Error group not found")).toBeVisible();
      await guardA.assertNoLeaks(`cross-project group ${crossProjectGroupUrl}`);

      // API parity check: A receives 404 (not 403) when targeting B's project header.
      const apiProbe = await api.rawGet("/sources", userA.token, userB.project.id);
      expect(apiProbe.status()).toBe(404);
    } finally {
      guardA.dispose();
      await sessionA.context.close();
    }

    // 2. Add a member to B's workspace (invite User A so A also has their own workspace to fall back on),
    //    then Owner B deletes the workspace from the Danger zone.
    const beforeInvite = Date.now();
    await api.createInvitation(userB.token, userB.workspace.id, {
      email: userA.email,
      role: "MEMBER",
      projectRoles: [{ project_id: userB.project.id, role: "VIEWER" }],
      locale: "en",
    });
    const inviteMail = await mailpit.waitForMessage(userA.email, {
      contains: "/invite#token=",
      afterMs: beforeInvite,
    });
    const inviteToken = mailpit.extractHashToken(mailpit.extractLink(inviteMail, "/invite"));
    const acceptRes = await page.request.post(`${E2E_API_URL}/invitations/accept`, {
      headers: { Authorization: `Bearer ${userA.token}` },
      data: { token: inviteToken },
    });
    expect(acceptRes.ok()).toBe(true);

    // Sanity check: before deletion, member A can read B's sources over the API.
    const memberBeforeDelete = await api.rawGet("/sources", userA.token, userB.project.id);
    expect(memberBeforeDelete.status()).toBe(200);

    // Owner B signs in, opens Workspace settings -> Danger zone, and deletes the company workspace.
    await signInViaUi(page, userB.username, userB.password);
    await page.waitForURL(/\/w\/[^/]+\/p\/[^/]+\/dashboard$/);

    await page.goto(`/w/${encodeURIComponent(userB.workspace.slug)}/settings`);
    await expect(page.getByRole("heading", { name: "Danger zone" })).toBeVisible();
    await page.getByRole("button", { name: "Delete workspace" }).click();

    const deleteDialog = page.getByRole("alertdialog", {
      name: `Delete workspace “${secretWsName}”?`,
    });
    await expect(deleteDialog).toBeVisible();
    const restoreDays = config.workspace_restore_days;
    await expect(
      deleteDialog.getByText(new RegExp(`${restoreDays} day${restoreDays === 1 ? "" : "s"}`)),
    ).toBeVisible();
    await expect(deleteDialog.getByText(/stay disabled after restore/i)).toBeVisible();

    await deleteDialog.getByLabel(/Type the workspace name to confirm/).fill(secretWsName);
    await deleteDialog.getByRole("button", { name: "Delete workspace" }).click();

    // Redirects away from the deleted workspace (to /account since B has no other workspace).
    await page.waitForURL(/\/account(\?.*)?$/);

    // 3. Member A immediately receives "not found" in the UI (with zero DOM flash or API leak)
    //    and 404 from the API.
    const memberAfterDeleteApi = await api.rawGet("/sources", userA.token, userB.project.id);
    expect(memberAfterDeleteApi.status()).toBe(404);

    const memberSession = await openFreshPage(browser);
    const memberGuard = await installSecretLeakGuard(memberSession.page, secretsB);
    try {
      await signInViaUi(memberSession.page, userA.username, userA.password);
      await memberSession.page.waitForURL(/\/w\/[^/]+\/p\/[^/]+\/dashboard$/);

      const deletedSourcesUrl = `/w/${encodeURIComponent(userB.workspace.slug)}/p/${encodeURIComponent(userB.project.slug)}/sources`;
      await memberSession.page.goto(deletedSourcesUrl);
      await expect(
        memberSession.page.getByRole("heading", { name: "Not found or you have no access" }),
      ).toBeVisible();
      await memberGuard.assertNoLeaks(`deleted workspace member ${deletedSourcesUrl}`);
    } finally {
      memberGuard.dispose();
      await memberSession.context.close();
    }

    // 4. Owner B opens Deleted workspaces in Account settings, sees the purge date, and restores it.
    await page.goto("/account?tab=deleted-workspaces");
    await expect(page.getByRole("heading", { name: "Deleted workspaces" })).toBeVisible();
    await expect(page.getByText(secretWsName)).toBeVisible();
    await expect(page.getByText(/Permanently deleted after/)).toBeVisible();

    await page.getByRole("button", { name: `Restore workspace ${secretWsName}` }).click();
    await expect(page.getByRole("link", { name: "Open workspace" })).toBeVisible();

    // 5. After restore, Owner B's data is back and sources remain disabled until re-enabled.
    // Positive control for installSecretLeakGuard: in Owner B's own session, opening B's own
    // sources page (which loads B's sources via the backend API) must record a hit for
    // secretSourceName in both the injected DOM observer and 2xx JSON API responses.
    const guardB = await installSecretLeakGuard(page, [secretSourceName]);
    try {
      await page.goto(
        `/w/${encodeURIComponent(userB.workspace.slug)}/p/${encodeURIComponent(userB.project.slug)}/sources`,
      );
      await expect(page.getByText(secretSourceName)).toBeVisible();
      await guardB.expectHit(secretSourceName, "positive control: owner B sources");
    } finally {
      guardB.dispose();
    }

    const sourcesAfterRestore = await api.listSources(userB.token, userB.project.id);
    const restoredSource = sourcesAfterRestore.find((s) => s.id === sourceB.id);
    expect(restoredSource).toBeDefined();
    expect(restoredSource?.enabled).toBe(false);

    // Log group data is back as well.
    await page.goto(
      `/w/${encodeURIComponent(userB.workspace.slug)}/p/${encodeURIComponent(userB.project.slug)}/logs/groups/${groupB.id}`,
    );
    await expect(page.getByRole("heading", { name: secretLogMessage })).toBeVisible();
  });

  test("redirects the owner to another accessible workspace's project after deleting a company workspace", async ({
    page,
    api,
    mailpit,
  }) => {
    const config = await api.getAuthConfig();
    requireStackCapability(
      config.registration_enabled,
      "REGISTRATION_ENABLED is false on this stack",
    );

    const otherWorkspaceName = `Fallback Co ${uniqueTag("fb")}`;
    const otherOwner = await api.registerAndVerifyUser({
      prefix: "fbowner",
      accountType: "COMPANY",
      workspaceName: otherWorkspaceName,
    });

    const deletedWorkspaceName = `Closing Co ${uniqueTag("del")}`;
    const owner = await api.registerAndVerifyUser({
      prefix: "delowner",
      accountType: "COMPANY",
      workspaceName: deletedWorkspaceName,
    });

    // Give `owner` access to `otherOwner`'s workspace and project so another workspace remains after delete.
    const beforeInvite = Date.now();
    await api.createInvitation(otherOwner.token, otherOwner.workspace.id, {
      email: owner.email,
      role: "MEMBER",
      projectRoles: [{ project_id: otherOwner.project.id, role: "VIEWER" }],
      locale: "en",
    });
    const inviteMail = await mailpit.waitForMessage(owner.email, {
      contains: "/invite#token=",
      afterMs: beforeInvite,
    });
    const inviteToken = mailpit.extractHashToken(mailpit.extractLink(inviteMail, "/invite"));
    const acceptRes = await page.request.post(`${E2E_API_URL}/invitations/accept`, {
      headers: { Authorization: `Bearer ${owner.token}` },
      data: { token: inviteToken },
    });
    expect(acceptRes.ok()).toBe(true);

    // Owner signs in, navigates to their own company workspace settings, and deletes it.
    await signInViaUi(page, owner.username, owner.password);
    await page.waitForURL(/\/w\/[^/]+\/p\/[^/]+\/dashboard$/);

    await page.goto(`/w/${encodeURIComponent(owner.workspace.slug)}/settings`);
    await expect(page.getByRole("heading", { name: "Danger zone" })).toBeVisible();
    await page.getByRole("button", { name: "Delete workspace" }).click();

    const deleteDialog = page.getByRole("alertdialog", {
      name: `Delete workspace “${deletedWorkspaceName}”?`,
    });
    await expect(deleteDialog).toBeVisible();
    await deleteDialog.getByLabel(/Type the workspace name to confirm/).fill(deletedWorkspaceName);
    await deleteDialog.getByRole("button", { name: "Delete workspace" }).click();

    // Lands directly on the remaining accessible workspace's project dashboard.
    await page.waitForURL(
      new RegExp(`/w/${otherOwner.workspace.slug}/p/${otherOwner.project.slug}/dashboard$`),
    );
    const switcher = page.getByRole("button", { name: /^Workspace:/ });
    await expect(switcher).toContainText(otherWorkspaceName);
  });
});
