import { expect, requireStackCapability, signInViaUi, test } from "./fixtures";
import { uniqueTag } from "./helpers/env";

test.describe("Self-registration and e-mail verification", () => {
  test("registers a personal account, verifies e-mail via Mailpit, signs in, and sees personal workspace", async ({
    page,
    api,
    mailpit,
  }) => {
    const config = await api.getAuthConfig();
    requireStackCapability(
      config.registration_enabled,
      "REGISTRATION_ENABLED is false on this stack; start with docker-compose.e2e.yml",
    );

    const tag = uniqueTag("reg");
    const username = tag;
    const email = `${tag}@e2e.faultlens.test`;
    const workspaceName = `Personal ${tag}`;
    const password = "RegPass!2026";
    const beforeSubmit = Date.now();

    await page.goto("/register");
    await expect(page.getByRole("heading", { name: "Create an account" })).toBeVisible();

    // Personal account type is selected by default; fill workspace name and credentials.
    await expect(page.getByRole("radio", { name: /Personal/ })).toHaveAttribute(
      "aria-checked",
      "true",
    );
    await page.getByLabel("Workspace name (optional)").fill(workspaceName);
    await page.getByLabel("Username").fill(username);
    await page.getByLabel("E-mail").fill(email);
    await page.getByLabel("Password", { exact: true }).fill(password);
    await page.getByLabel("Confirm password", { exact: true }).fill(password);
    await page.getByRole("button", { name: "Create account" }).click();

    await expect(page.getByRole("heading", { name: "Check your inbox" })).toBeVisible();
    await expect(page.getByText(email)).toBeVisible();

    // Read the verification e-mail from Mailpit and open the link in the browser.
    const message = await mailpit.waitForMessage(email, {
      contains: "/verify-email#token=",
      afterMs: beforeSubmit,
    });
    const verifyLink = mailpit.extractLink(message, "/verify-email");
    await page.goto(verifyLink);

    await expect(page.getByRole("heading", { name: "Verify your e-mail" })).toBeVisible();
    await page.getByLabel("Password", { exact: true }).fill(password);
    await page.getByRole("button", { name: "Verify my e-mail" }).click();

    // Lands in the newly created personal workspace's project dashboard.
    await page.waitForURL(/\/w\/[^/]+\/p\/[^/]+\/dashboard$/);

    const switcher = page.getByRole("button", { name: /^Workspace:/ });
    await expect(switcher).toContainText(workspaceName);

    // Sign out, then sign back in with the verified credentials and verify personal workspace persists.
    await page.getByRole("button", { name: "User menu" }).click();
    await page.getByRole("menuitem", { name: "Sign out" }).click();
    await page.waitForURL(/\/login$/);

    await signInViaUi(page, email, password);
    await page.waitForURL(/\/w\/[^/]+\/p\/[^/]+\/dashboard$/);

    await switcher.click();
    await expect(page.getByRole("option", { name: new RegExp(workspaceName) })).toBeVisible();
    await expect(page.getByRole("option", { name: /Owner/ })).toBeVisible();
  });
});
