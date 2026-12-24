import { screen, waitFor, within } from "@/test/rtl";
import userEvent from "@testing-library/user-event";
import { http, HttpResponse } from "msw";
import { beforeEach, describe, expect, it } from "vitest";
import { SESSION_COOKIE, useAuthStore } from "@/features/auth/store/auth.store";
import { API, fail, server } from "@/test/msw/server";
import { renderWithQuery } from "@/test/utils";
import { ConfirmAccountDeletionPanel } from "./ConfirmAccountDeletionPanel";

const DELETE = "Hesabımı kalıcı olarak sil";

describe("ConfirmAccountDeletionPanel", () => {
  beforeEach(() => {
    useAuthStore.setState({ token: null, user: null });
    window.history.replaceState(null, "", "/confirm-account-deletion");
  });

  it("scrubs #token before any request, waits for the button, then deletes and clears any local session", async () => {
    let calls = 0;
    let hashDuringConfirm: string | undefined;
    let body: unknown;
    server.use(
      http.post(`${API}/account/delete/confirm`, async ({ request }) => {
        calls += 1;
        hashDuringConfirm = window.location.hash;
        body = await request.json();
        return new HttpResponse(null, { status: 204 });
      }),
    );
    // The deleted user may still be signed in in this very browser.
    useAuthStore.setState({ token: "t", user: { username: "ayse", role: "VIEWER" } });
    document.cookie = `${SESSION_COOKIE}=9999999999; path=/`;
    window.history.replaceState(null, "", "/confirm-account-deletion#token=delete-secret-1");
    const { client } = renderWithQuery(<ConfirmAccountDeletionPanel />);
    client.setQueryData(["secret"], 1);

    await waitFor(() => expect(window.location.hash).toBe(""));
    expect(calls).toBe(0);
    expect(screen.getByRole("heading", { name: "Hesap silme işlemini onaylayın" })).toHaveFocus();

    await userEvent.setup().click(screen.getByRole("button", { name: DELETE }));

    const done = await screen.findByRole("heading", { name: "Hesabınız silindi" });
    await waitFor(() => expect(done).toHaveFocus());
    expect(hashDuringConfirm).toBe("");
    expect(body).toEqual({ token: "delete-secret-1" });
    expect(useAuthStore.getState().token).toBeNull();
    expect(useAuthStore.getState().user).toBeNull();
    expect(client.getQueryData(["secret"])).toBeUndefined();
    expect(screen.getByRole("link", { name: "Ana sayfaya dön" })).toHaveAttribute("href", "/");
  });

  it("explains a missing token without any request", async () => {
    let calls = 0;
    server.use(
      http.post(`${API}/account/delete/confirm`, () => {
        calls += 1;
        return new HttpResponse(null, { status: 204 });
      }),
    );
    renderWithQuery(<ConfirmAccountDeletionPanel initialToken={null} />);

    expect(screen.getByRole("heading", { name: "Onay bağlantısı eksik" })).toBeInTheDocument();
    expect(screen.queryByRole("button", { name: DELETE })).toBeNull();
    await waitFor(() => expect(calls).toBe(0));
  });

  it.each([
    ["TOKEN_EXPIRED", "Bağlantının süresi doldu"],
    ["INVALID_TOKEN", "Geçersiz onay bağlantısı"],
    ["ACCOUNT_MANAGED", "Hesabınız firmanız tarafından yönetiliyor"],
    ["LAST_PLATFORM_ADMIN", "Son platform yöneticisi silinemez"],
    ["DEFAULT_WORKSPACE_OWNER", "Önce varsayılan çalışma alanının sahipliğini devredin"],
  ])("shows the %s state and keeps the session", async (code, heading) => {
    useAuthStore.setState({ token: "t", user: { username: "ayse", role: "VIEWER" } });
    server.use(
      http.post(`${API}/account/delete/confirm`, () =>
        HttpResponse.json(fail(code, code), { status: 400 }),
      ),
    );
    renderWithQuery(<ConfirmAccountDeletionPanel initialToken="tok" />);

    await userEvent.setup().click(screen.getByRole("button", { name: DELETE }));

    expect(await screen.findByRole("heading", { name: heading })).toBeInTheDocument();
    expect(useAuthStore.getState().token).toBe("t");
  });

  it("lists the workspaces that still need an owner (409)", async () => {
    server.use(
      http.post(`${API}/account/delete/confirm`, () =>
        HttpResponse.json(
          {
            success: false,
            error: {
              code: "OWNERSHIP_TRANSFER_REQUIRED",
              message: "transfer",
              details: [{ slug: "acme", name: "Acme Corp" }],
            },
          },
          { status: 409 },
        ),
      ),
    );
    renderWithQuery(<ConfirmAccountDeletionPanel initialToken="tok" />);

    await userEvent.setup().click(screen.getByRole("button", { name: DELETE }));

    const heading = await screen.findByRole("heading", {
      name: "Önce çalışma alanı sahipliğini devredin",
    });
    const list = within(heading.parentElement as HTMLElement).getByRole("list");
    expect(within(list).getByText("Acme Corp")).toBeInTheDocument();
    expect(within(list).getByRole("link", { name: /Ayarları aç/ })).toHaveAttribute(
      "href",
      "/w/acme/settings",
    );
  });

  it("keeps the link usable after a transient failure", async () => {
    server.use(
      http.post(`${API}/account/delete/confirm`, () =>
        HttpResponse.json(fail("INTERNAL_ERROR", "boom"), { status: 500 }),
      ),
    );
    renderWithQuery(<ConfirmAccountDeletionPanel initialToken="tok" />);

    await userEvent.setup().click(screen.getByRole("button", { name: DELETE }));

    expect(await screen.findByRole("alert")).toHaveTextContent("Bağlantınız hâlâ geçerli");
    expect(screen.getByRole("button", { name: DELETE })).toBeEnabled();
  });

  it("says a super owner cannot delete their own account (403)", async () => {
    server.use(
      http.post(`${API}/account/delete/confirm`, () =>
        HttpResponse.json(fail("SUPER_OWNER_PROTECTED", "English"), { status: 403 }),
      ),
    );
    renderWithQuery(<ConfirmAccountDeletionPanel initialToken="tok" />);

    await userEvent.setup().click(screen.getByRole("button", { name: DELETE }));

    expect(await screen.findByRole("alert")).toHaveTextContent(
      "süper sahip kendi hesabını silemez",
    );
  });
});
