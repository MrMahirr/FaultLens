import { screen, waitFor, within } from "@/test/rtl";
import userEvent from "@testing-library/user-event";
import { http, HttpResponse } from "msw";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { useAuthStore } from "@/features/auth/store/auth.store";
import { navigateTo } from "@/shared/lib/navigation";
import { API, fail, server } from "@/test/msw/server";
import { renderWithQuery } from "@/test/utils";
import { AccountDangerZoneCard } from "./AccountDangerZoneCard";

vi.mock("@/shared/lib/navigation", () => ({ navigateTo: vi.fn() }));

function renderCard(hasPassword = true) {
  return renderWithQuery(
    <AccountDangerZoneCard username="ayse" hasPassword={hasPassword} isLoading={false} />,
  );
}

async function openDialog() {
  const user = userEvent.setup();
  await user.click(screen.getByRole("button", { name: "Hesabı sil" }));
  const dialog = await screen.findByRole("alertdialog");
  return { user, dialog };
}

const submit = (dialog: HTMLElement) =>
  within(dialog).getByRole("button", { name: /Hesabımı kalıcı olarak sil|Onay bağlantısı gönder/ });

async function fillAndSubmit(
  user: ReturnType<typeof userEvent.setup>,
  dialog: HTMLElement,
  password?: string,
) {
  await user.type(within(dialog).getByLabelText(/kullanıcı adınızı yazın/), "ayse");
  if (password !== undefined) {
    await user.type(within(dialog).getByLabelText(/Mevcut şifre/), password);
  }
  await user.click(submit(dialog));
}

function refreshSpy() {
  const calls = { count: 0 };
  server.use(
    http.post(`${API}/auth/refresh`, () => {
      calls.count += 1;
      return HttpResponse.json(fail("INVALID_TOKEN", "no"), { status: 401 });
    }),
  );
  return calls;
}

describe("AccountDangerZoneCard delete flow", () => {
  beforeEach(() => {
    vi.mocked(navigateTo).mockClear();
    useAuthStore.setState({ token: "t", user: { username: "ayse", role: "VIEWER" } });
  });

  it("is never one click: the dialog stays closed-to-action until the username (and password) match", async () => {
    let called = 0;
    server.use(
      http.post(`${API}/account/delete`, () => {
        called += 1;
        return new HttpResponse(null, { status: 204 });
      }),
    );
    renderCard();
    const { user, dialog } = await openDialog();

    expect(submit(dialog)).toBeDisabled();
    await user.type(within(dialog).getByLabelText(/kullanıcı adınızı yazın/), "ays");
    await user.type(within(dialog).getByLabelText(/Mevcut şifre/), "Secret-1!");
    expect(submit(dialog)).toBeDisabled();

    await user.type(within(dialog).getByLabelText(/kullanıcı adınızı yazın/), "e");
    expect(submit(dialog)).toBeEnabled();
    expect(called).toBe(0);
  });

  it("deletes with the password (204), clears the session and goes to the landing page notice", async () => {
    let body: unknown;
    server.use(
      http.post(`${API}/account/delete`, async ({ request }) => {
        body = await request.json();
        return new HttpResponse(null, { status: 204 });
      }),
    );
    const { client } = renderCard();
    client.setQueryData(["secret"], 1);
    const { user, dialog } = await openDialog();

    await fillAndSubmit(user, dialog, "Secret-1!");

    await waitFor(() => expect(navigateTo).toHaveBeenCalledWith("/?notice=account_deleted"));
    expect(body).toEqual({ password: "Secret-1!" });
    expect(useAuthStore.getState().token).toBeNull();
    expect(useAuthStore.getState().user).toBeNull();
    expect(client.getQueryData(["secret"])).toBeUndefined();
  });

  it("asks a passwordless account to confirm by e-mail (202) and keeps the session", async () => {
    let body: unknown;
    server.use(
      http.post(`${API}/account/delete`, async ({ request }) => {
        body = await request.json();
        return HttpResponse.json({ success: true }, { status: 202 });
      }),
    );
    renderCard(false);
    const { user, dialog } = await openDialog();

    expect(within(dialog).queryByLabelText(/Mevcut şifre/)).toBeNull();
    await fillAndSubmit(user, dialog);

    expect(
      await screen.findByRole("heading", { name: "Onay bağlantısı e-postanıza gönderildi" }),
    ).toBeInTheDocument();
    expect(body).toEqual({});
    // Focus moves to the Close button of the confirmation, not to the page behind the dialog.
    await waitFor(() => expect(document.activeElement).toHaveTextContent("Kapat"));
    expect(navigateTo).not.toHaveBeenCalled();
    expect(useAuthStore.getState().token).toBe("t");
  });

  it("lists the workspaces that need an owner (409), with links to their settings", async () => {
    server.use(
      http.post(`${API}/account/delete`, () =>
        HttpResponse.json(
          {
            success: false,
            error: {
              code: "OWNERSHIP_TRANSFER_REQUIRED",
              message: "transfer",
              details: [{ slug: "acme", name: "Acme Corp" }, "Beta Team (beta)"],
            },
          },
          { status: 409 },
        ),
      ),
    );
    renderCard();
    const { user, dialog } = await openDialog();

    await fillAndSubmit(user, dialog, "Secret-1!");

    expect(
      await within(dialog).findByText("Önce çalışma alanı sahipliğini devredin"),
    ).toBeVisible();
    const links = within(dialog).getAllByRole("link", { name: /Ayarları aç/ });
    expect(links.map((l) => l.getAttribute("href"))).toEqual([
      "/w/acme/settings",
      "/w/beta/settings",
    ]);
    expect(within(dialog).getByText("Acme Corp")).toBeInTheDocument();
    expect(within(dialog).getByText("Beta Team")).toBeInTheDocument();
    expect(useAuthStore.getState().token).toBe("t");
  });

  it("explains that a company-managed account cannot be deleted (403)", async () => {
    server.use(
      http.post(`${API}/account/delete`, () =>
        HttpResponse.json(fail("ACCOUNT_MANAGED", "managed"), { status: 403 }),
      ),
    );
    renderCard();
    const { user, dialog } = await openDialog();

    await fillAndSubmit(user, dialog, "Secret-1!");

    expect(await within(dialog).findByRole("alert")).toHaveTextContent(
      "Bu hesap firmanız tarafından yönetiliyor",
    );
    expect(useAuthStore.getState().token).toBe("t");
  });

  it("explains that the last platform admin cannot be deleted (409)", async () => {
    server.use(
      http.post(`${API}/account/delete`, () =>
        HttpResponse.json(fail("LAST_PLATFORM_ADMIN", "last"), { status: 409 }),
      ),
    );
    renderCard();
    const { user, dialog } = await openDialog();

    await fillAndSubmit(user, dialog, "Secret-1!");

    expect(await within(dialog).findByRole("alert")).toHaveTextContent("son yöneticisi");
  });

  it("says a super owner cannot delete their own account (403)", async () => {
    server.use(
      http.post(`${API}/account/delete`, () =>
        HttpResponse.json(fail("SUPER_OWNER_PROTECTED", "English"), { status: 403 }),
      ),
    );
    renderCard();
    const { user, dialog } = await openDialog();

    await fillAndSubmit(user, dialog, "Secret-1!");

    expect(await within(dialog).findByRole("alert")).toHaveTextContent(
      "süper sahip kendi hesabını silemez",
    );
  });

  it("explains the default-workspace owner block (409) with its own message and no list", async () => {
    server.use(
      http.post(`${API}/account/delete`, () =>
        HttpResponse.json(fail("DEFAULT_WORKSPACE_OWNER", "default"), { status: 409 }),
      ),
    );
    renderCard();
    const { user, dialog } = await openDialog();

    await fillAndSubmit(user, dialog, "Secret-1!");

    expect(await within(dialog).findByRole("alert")).toHaveTextContent(
      "Varsayılan çalışma alanınızın sahibisiniz",
    );
    expect(within(dialog).queryByRole("list")).toBeNull();
    expect(useAuthStore.getState().token).toBe("t");
  });

  it("shows a wrong password (401) as a field error without signing the user out", async () => {
    const refresh = refreshSpy();
    server.use(
      http.post(`${API}/account/delete`, () =>
        HttpResponse.json(fail("INVALID_CREDENTIALS", "Invalid credentials"), { status: 401 }),
      ),
    );
    renderCard();
    const { user, dialog } = await openDialog();

    await fillAndSubmit(user, dialog, "wrong");

    expect(
      await within(dialog).findByText("Şifre hatalı. Lütfen tekrar deneyin."),
    ).toBeInTheDocument();
    expect(refresh.count).toBe(0);
    expect(useAuthStore.getState().token).toBe("t");
    expect(navigateTo).not.toHaveBeenCalled();
  });

  it("shows the Retry-After seconds when locked out (429)", async () => {
    server.use(
      http.post(`${API}/account/delete`, () =>
        HttpResponse.json(fail("LOGIN_LOCKED", "locked"), {
          status: 429,
          headers: { "Retry-After": "300" },
        }),
      ),
    );
    renderCard();
    const { user, dialog } = await openDialog();

    await fillAndSubmit(user, dialog, "Secret-1!");

    expect(await within(dialog).findByRole("alert")).toHaveTextContent("300 sn sonra");
  });

  it("closes without doing anything on Cancel", async () => {
    renderCard();
    const { user, dialog } = await openDialog();

    await user.click(within(dialog).getByRole("button", { name: "Vazgeç" }));

    await waitFor(() => expect(screen.queryByRole("alertdialog")).toBeNull());
    expect(useAuthStore.getState().token).toBe("t");
  });
});
