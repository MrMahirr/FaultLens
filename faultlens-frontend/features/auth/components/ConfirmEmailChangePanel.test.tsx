import { screen, waitFor } from "@/test/rtl";
import userEvent from "@testing-library/user-event";
import { http, HttpResponse } from "msw";
import { beforeEach, describe, expect, it } from "vitest";
import { useAuthStore } from "@/features/auth/store/auth.store";
import { API, fail, ok, server } from "@/test/msw/server";
import { renderWithQuery } from "@/test/utils";
import { ConfirmEmailChangePanel } from "./ConfirmEmailChangePanel";

const CONFIRM = "E-posta değişikliğini onayla";

function previewHandler(
  counter = { calls: 0, body: undefined as unknown, hash: undefined as string | undefined },
) {
  return {
    counter,
    handler: http.post(`${API}/auth/email/change/preview`, async ({ request }) => {
      counter.calls += 1;
      counter.hash = window.location.hash;
      counter.body = await request.json();
      return HttpResponse.json(ok({ username: "ayse", new_email_masked: "n***@example.com" }));
    }),
  };
}

describe("ConfirmEmailChangePanel", () => {
  beforeEach(() => {
    useAuthStore.setState({ token: null, user: null });
    window.history.replaceState(null, "", "/confirm-email-change");
  });

  it("scrubs #token before any request, previews the change, and only confirms on the button", async () => {
    let confirmCalls = 0;
    let hashDuringConfirm: string | undefined;
    let confirmBody: unknown;
    const preview = previewHandler();
    server.use(
      preview.handler,
      http.post(`${API}/auth/email/change/confirm`, async ({ request }) => {
        confirmCalls += 1;
        hashDuringConfirm = window.location.hash;
        confirmBody = await request.json();
        return HttpResponse.json(ok({ status: "EMAIL_CHANGED" }));
      }),
    );
    window.history.replaceState(null, "", "/confirm-email-change#token=change-secret-1");
    renderWithQuery(<ConfirmEmailChangePanel />);

    expect(await screen.findByText("n***@example.com")).toBeInTheDocument();
    expect(screen.getByText("ayse")).toBeInTheDocument();
    expect(preview.counter.hash).toBe("");
    expect(window.location.hash).toBe("");
    expect(preview.counter.body).toEqual({ token: "change-secret-1" });
    // Previewing is read-only; nothing was consumed.
    expect(confirmCalls).toBe(0);
    expect(
      screen.getByRole("heading", { name: "Yeni e-posta adresinizi onaylayın" }),
    ).toHaveFocus();

    await userEvent.setup().click(screen.getByRole("button", { name: CONFIRM }));

    const done = await screen.findByRole("heading", { name: "E-posta adresiniz güncellendi" });
    await waitFor(() => expect(done).toHaveFocus());
    expect(hashDuringConfirm).toBe("");
    expect(confirmBody).toEqual({ token: "change-secret-1" });
    expect(confirmCalls).toBe(1);
    expect(screen.getByRole("link", { name: "Giriş yap" })).toHaveAttribute("href", "/login");
  });

  it("offers the account page to a signed-in user after confirming", async () => {
    useAuthStore.setState({ token: "t", user: { username: "ayse", role: "VIEWER" } });
    server.use(
      previewHandler().handler,
      http.post(`${API}/auth/email/change/confirm`, () =>
        HttpResponse.json(ok({ status: "EMAIL_CHANGED" })),
      ),
    );
    renderWithQuery(<ConfirmEmailChangePanel initialToken="tok" />);

    await userEvent.setup().click(await screen.findByRole("button", { name: CONFIRM }));

    expect(await screen.findByRole("link", { name: "Hesap ayarlarına dön" })).toHaveAttribute(
      "href",
      "/account?tab=account",
    );
  });

  it("explains a missing token without any request", async () => {
    const preview = previewHandler();
    let confirmCalls = 0;
    server.use(
      preview.handler,
      http.post(`${API}/auth/email/change/confirm`, () => {
        confirmCalls += 1;
        return HttpResponse.json(ok({ status: "EMAIL_CHANGED" }));
      }),
    );
    renderWithQuery(<ConfirmEmailChangePanel initialToken={null} />);

    expect(screen.getByRole("heading", { name: "Onay bağlantısı eksik" })).toBeInTheDocument();
    expect(screen.queryByRole("button", { name: CONFIRM })).toBeNull();
    await waitFor(() => expect(preview.counter.calls).toBe(0));
    expect(confirmCalls).toBe(0);
  });

  it.each([
    ["TOKEN_EXPIRED", "Bağlantının süresi doldu"],
    ["INVALID_TOKEN", "Geçersiz onay bağlantısı"],
  ])(
    "shows the %s state straight from the preview, with no confirm button",
    async (code, heading) => {
      server.use(
        http.post(`${API}/auth/email/change/preview`, () =>
          HttpResponse.json(fail(code, code), { status: 400 }),
        ),
      );
      renderWithQuery(<ConfirmEmailChangePanel initialToken="tok" />);

      expect(await screen.findByRole("heading", { name: heading })).toBeInTheDocument();
      expect(screen.queryByRole("button", { name: CONFIRM })).toBeNull();
    },
  );

  it.each([
    ["TOKEN_EXPIRED", "Bağlantının süresi doldu"],
    ["INVALID_TOKEN", "Geçersiz onay bağlantısı"],
    ["EMAIL_TAKEN", "Bu e-posta adresi artık kullanılamıyor"],
  ])("shows the %s state when confirming", async (code, heading) => {
    server.use(
      previewHandler().handler,
      http.post(`${API}/auth/email/change/confirm`, () =>
        HttpResponse.json(fail(code, code), { status: 400 }),
      ),
    );
    renderWithQuery(<ConfirmEmailChangePanel initialToken="tok" />);

    await userEvent.setup().click(await screen.findByRole("button", { name: CONFIRM }));

    expect(await screen.findByRole("heading", { name: heading })).toBeInTheDocument();
  });

  it("still lets the user confirm when the preview itself fails, and retries after a transient error", async () => {
    server.use(
      http.post(`${API}/auth/email/change/preview`, () =>
        HttpResponse.json(fail("INTERNAL_ERROR", "boom"), { status: 500 }),
      ),
      http.post(`${API}/auth/email/change/confirm`, () =>
        HttpResponse.json(fail("INTERNAL_ERROR", "boom"), { status: 500 }),
      ),
    );
    renderWithQuery(<ConfirmEmailChangePanel initialToken="tok" />);

    await userEvent.setup().click(await screen.findByRole("button", { name: CONFIRM }));

    expect(await screen.findByRole("alert")).toHaveTextContent("Bağlantınız hâlâ geçerli");
    expect(screen.getByRole("button", { name: CONFIRM })).toBeEnabled();
  });
});
