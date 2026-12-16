import { screen, waitFor } from "@/test/rtl";
import userEvent from "@testing-library/user-event";
import { http, HttpResponse } from "msw";
import { beforeEach, describe, expect, it } from "vitest";
import { useAuthStore } from "@/features/auth/store/auth.store";
import { API, fail, ok, server } from "@/test/msw/server";
import { renderWithQuery } from "@/test/utils";
import { ConfirmEmailPanel } from "./ConfirmEmailPanel";

describe("ConfirmEmailPanel", () => {
  beforeEach(() => {
    useAuthStore.setState({ token: null, user: null });
    window.history.replaceState(null, "", "/confirm-email");
  });

  it("clears #token, waits for the button, confirms and never signs anyone in", async () => {
    let called = 0;
    let sentBody: unknown;
    let hashDuringConfirm: string | undefined;
    server.use(
      http.post(`${API}/auth/email/confirm`, async ({ request }) => {
        called += 1;
        hashDuringConfirm = window.location.hash;
        sentBody = await request.json();
        return HttpResponse.json(ok({ status: "EMAIL_CONFIRMED" }));
      }),
    );
    window.history.replaceState(null, "", "/confirm-email#token=confirm-secret-1");
    renderWithQuery(<ConfirmEmailPanel />);

    await waitFor(() => expect(window.location.hash).toBe(""));
    expect(called).toBe(0);
    expect(screen.getByRole("heading", { name: "E-posta adresinizi doğrulayın" })).toHaveFocus();

    const user = userEvent.setup();
    await user.click(screen.getByRole("button", { name: "E-posta adresimi doğrula" }));

    const done = await screen.findByRole("heading", { name: "E-posta adresiniz doğrulandı" });
    await waitFor(() => expect(done).toHaveFocus());
    expect(sentBody).toEqual({ token: "confirm-secret-1" });
    // The secret was gone from the address bar before the request left.
    expect(hashDuringConfirm).toBe("");
    expect(useAuthStore.getState().user).toBeNull();
    expect(screen.getByRole("link", { name: "Giriş yap" })).toHaveAttribute("href", "/login");
  });

  it("offers the account page to a signed-in user", async () => {
    useAuthStore.setState({ token: "t", user: { username: "ayse", role: "VIEWER" } });
    server.use(
      http.post(`${API}/auth/email/confirm`, () =>
        HttpResponse.json(ok({ status: "EMAIL_CONFIRMED" })),
      ),
    );
    renderWithQuery(<ConfirmEmailPanel initialToken="tok" />);

    await userEvent.setup().click(screen.getByRole("button", { name: "E-posta adresimi doğrula" }));

    expect(await screen.findByRole("link", { name: "Hesap ayarlarına dön" })).toHaveAttribute(
      "href",
      "/account?tab=account",
    );
  });

  it.each([
    ["TOKEN_EXPIRED", "Bağlantının süresi doldu"],
    ["INVALID_TOKEN", "Geçersiz doğrulama bağlantısı"],
    ["ALREADY_VERIFIED", "E-posta adresiniz zaten doğrulanmış"],
  ])("shows the %s state", async (code, heading) => {
    server.use(
      http.post(`${API}/auth/email/confirm`, () =>
        HttpResponse.json(fail(code, code), { status: 400 }),
      ),
    );
    renderWithQuery(<ConfirmEmailPanel initialToken="tok" />);

    await userEvent.setup().click(screen.getByRole("button", { name: "E-posta adresimi doğrula" }));

    expect(await screen.findByRole("heading", { name: heading })).toBeInTheDocument();
  });

  it("keeps the link usable and announces a retry hint on a transient failure", async () => {
    server.use(
      http.post(`${API}/auth/email/confirm`, () =>
        HttpResponse.json(fail("INTERNAL_ERROR", "boom"), { status: 500 }),
      ),
    );
    renderWithQuery(<ConfirmEmailPanel initialToken="tok" />);

    await userEvent.setup().click(screen.getByRole("button", { name: "E-posta adresimi doğrula" }));

    expect(await screen.findByRole("alert")).toHaveTextContent("tekrar deneyin");
    expect(screen.getByRole("button", { name: "E-posta adresimi doğrula" })).toBeEnabled();
  });

  it("explains a missing token", () => {
    renderWithQuery(<ConfirmEmailPanel />);

    expect(screen.getByRole("heading", { name: "Doğrulama bağlantısı eksik" })).toBeInTheDocument();
    expect(screen.queryByRole("button", { name: "E-posta adresimi doğrula" })).toBeNull();
  });
});
