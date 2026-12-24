import { screen, waitFor } from "@/test/rtl";
import userEvent from "@testing-library/user-event";
import { http, HttpResponse } from "msw";
import { beforeEach, describe, expect, it } from "vitest";
import { useAuthStore } from "@/features/auth/store/auth.store";
import { API, fail, ok, server } from "@/test/msw/server";
import { renderWithQuery } from "@/test/utils";
import { CancelEmailChangePanel } from "./CancelEmailChangePanel";

const CANCEL = "E-posta değişikliğini iptal et";

const preview = () =>
  http.post(`${API}/auth/email/change/preview`, () =>
    HttpResponse.json(ok({ username: "ayse", new_email_masked: "n***@example.com" })),
  );

describe("CancelEmailChangePanel", () => {
  beforeEach(() => {
    useAuthStore.setState({ token: null, user: null });
    window.history.replaceState(null, "", "/cancel-email-change");
  });

  it("scrubs #token before any request, shows what is being cancelled and cancels only on the button, without a session", async () => {
    let previewCalls = 0;
    let hashDuringPreview: string | undefined;
    let cancelCalls = 0;
    let hashDuringCancel: string | undefined;
    let cancelBody: unknown;
    server.use(
      http.post(`${API}/auth/email/change/preview`, () => {
        previewCalls += 1;
        hashDuringPreview = window.location.hash;
        return HttpResponse.json(ok({ username: "ayse", new_email_masked: "n***@example.com" }));
      }),
      http.post(`${API}/auth/email/change/cancel`, async ({ request }) => {
        cancelCalls += 1;
        hashDuringCancel = window.location.hash;
        cancelBody = await request.json();
        return HttpResponse.json(ok({ status: "EMAIL_CHANGE_CANCELLED" }));
      }),
    );
    window.history.replaceState(null, "", "/cancel-email-change#token=cancel-secret-1");
    renderWithQuery(<CancelEmailChangePanel />);

    expect(await screen.findByText("ayse")).toBeInTheDocument();
    expect(screen.getByText("n***@example.com")).toBeInTheDocument();
    expect(previewCalls).toBe(1);
    expect(hashDuringPreview).toBe("");
    expect(window.location.hash).toBe("");
    expect(cancelCalls).toBe(0);

    await userEvent.setup().click(screen.getByRole("button", { name: CANCEL }));

    const done = await screen.findByRole("heading", { name: "E-posta değişikliği iptal edildi" });
    await waitFor(() => expect(done).toHaveFocus());
    expect(hashDuringCancel).toBe("");
    expect(cancelBody).toEqual({ token: "cancel-secret-1" });
    expect(cancelCalls).toBe(1);
    expect(screen.getByRole("link", { name: "Giriş sayfasına dön" })).toHaveAttribute(
      "href",
      "/login",
    );
    // Cancelling never signs anyone in.
    expect(useAuthStore.getState().user).toBeNull();
  });

  it("still shows and runs the cancel button when the preview returns 400 INVALID_TOKEN", async () => {
    let cancelBody: unknown;
    server.use(
      http.post(`${API}/auth/email/change/preview`, () =>
        HttpResponse.json(fail("INVALID_TOKEN", "invalid"), { status: 400 }),
      ),
      http.post(`${API}/auth/email/change/cancel`, async ({ request }) => {
        cancelBody = await request.json();
        return HttpResponse.json(ok({ status: "EMAIL_CHANGE_CANCELLED" }));
      }),
    );
    renderWithQuery(<CancelEmailChangePanel initialToken="cancel-secret-2" />);

    const cancelButton = await screen.findByRole("button", { name: CANCEL });
    await waitFor(() =>
      expect(screen.queryByTestId("email-change-preview-loading")).not.toBeInTheDocument(),
    );
    expect(cancelButton).toBeEnabled();

    await userEvent.setup().click(cancelButton);

    expect(
      await screen.findByRole("heading", { name: "E-posta değişikliği iptal edildi" }),
    ).toBeInTheDocument();
    expect(cancelBody).toEqual({ token: "cancel-secret-2" });
  });

  it("explains a missing token without any request", async () => {
    let previewCalls = 0;
    let cancelCalls = 0;
    server.use(
      http.post(`${API}/auth/email/change/preview`, () => {
        previewCalls += 1;
        return HttpResponse.json(ok({ username: "ayse", new_email_masked: "n***@example.com" }));
      }),
      http.post(`${API}/auth/email/change/cancel`, () => {
        cancelCalls += 1;
        return HttpResponse.json(ok({ status: "EMAIL_CHANGE_CANCELLED" }));
      }),
    );
    renderWithQuery(<CancelEmailChangePanel initialToken={null} />);

    expect(screen.getByRole("heading", { name: "İptal bağlantısı eksik" })).toBeInTheDocument();
    expect(screen.queryByRole("button", { name: CANCEL })).toBeNull();
    await waitFor(() => expect(previewCalls).toBe(0));
    expect(cancelCalls).toBe(0);
  });

  it.each([
    ["TOKEN_EXPIRED", "Bağlantının süresi doldu"],
    ["INVALID_TOKEN", "Geçersiz iptal bağlantısı"],
  ])("shows the %s state", async (code, heading) => {
    server.use(
      preview(),
      http.post(`${API}/auth/email/change/cancel`, () =>
        HttpResponse.json(fail(code, code), { status: 400 }),
      ),
    );
    renderWithQuery(<CancelEmailChangePanel initialToken="tok" />);

    await userEvent.setup().click(await screen.findByRole("button", { name: CANCEL }));

    expect(await screen.findByRole("heading", { name: heading })).toBeInTheDocument();
  });

  it("keeps the link usable after a transient failure", async () => {
    server.use(
      preview(),
      http.post(`${API}/auth/email/change/cancel`, () =>
        HttpResponse.json(fail("INTERNAL_ERROR", "boom"), { status: 500 }),
      ),
    );
    renderWithQuery(<CancelEmailChangePanel initialToken="tok" />);

    await userEvent.setup().click(await screen.findByRole("button", { name: CANCEL }));

    expect(await screen.findByRole("alert")).toHaveTextContent("Bağlantınız hâlâ geçerli");
    expect(screen.getByRole("button", { name: CANCEL })).toBeEnabled();
  });
});
