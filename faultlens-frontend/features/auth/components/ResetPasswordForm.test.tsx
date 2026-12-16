import { screen, waitFor } from "@/test/rtl";
import userEvent from "@testing-library/user-event";
import { http, HttpResponse } from "msw";
import { beforeEach, describe, expect, it } from "vitest";
import { API, fail, ok, server } from "@/test/msw/server";
import { renderWithQuery } from "@/test/utils";
import { ResetPasswordForm } from "./ResetPasswordForm";

describe("ResetPasswordForm", () => {
  beforeEach(() => {
    window.history.replaceState(null, "", "/reset-password");
  });

  it("shows the missing token state when opened without a fragment token", () => {
    renderWithQuery(<ResetPasswordForm />);

    const heading = screen.getByRole("heading", { name: "Sıfırlama bağlantısı eksik" });
    expect(heading).toHaveFocus();
    expect(screen.getByRole("link", { name: "Yeni sıfırlama bağlantısı iste" })).toHaveAttribute(
      "href",
      "/forgot-password",
    );
  });

  it("reads #token from hash, scrubs it, validates password rules, and resets cleanly", async () => {
    let called = false;
    let sentBody: unknown;
    server.use(
      http.post(`${API}/auth/reset-password`, async ({ request }) => {
        called = true;
        sentBody = await request.json();
        return HttpResponse.json(ok({ status: "PASSWORD_RESET" }));
      }),
    );

    window.history.replaceState(null, "", "/reset-password#token=reset-tok-abc");
    const user = userEvent.setup();
    renderWithQuery(<ResetPasswordForm />);

    await waitFor(() => expect(window.location.hash).toBe(""));
    expect(called).toBe(false);
    expect(screen.getByRole("heading", { name: "Yeni şifre belirleyin" })).toHaveFocus();

    const newPassInput = screen.getByLabelText("Yeni şifre");
    const confirmInput = screen.getByLabelText("Yeni şifre (tekrar)");
    expect(newPassInput).toHaveAttribute("autocomplete", "new-password");
    expect(confirmInput).toHaveAttribute("autocomplete", "new-password");
    expect(newPassInput).toHaveAttribute("aria-describedby");

    // Multi-byte Turkish password over 72 UTF-8 bytes is rejected client-side.
    await user.type(newPassInput, "ş".repeat(40));
    await user.type(confirmInput, "ş".repeat(40));
    await user.click(screen.getByRole("button", { name: "Şifreyi güncelle" }));
    expect(await screen.findByText("Şifre en fazla 72 bayt (UTF-8) olabilir")).toBeInTheDocument();
    expect(called).toBe(false);

    // Valid strong password submits and transitions to the success state with login CTA.
    await user.clear(newPassInput);
    await user.clear(confirmInput);
    await user.type(newPassInput, "Strong-New-Pass-1!");
    await user.type(confirmInput, "Strong-New-Pass-1!");
    await user.click(screen.getByRole("button", { name: "Şifreyi güncelle" }));

    const successHeading = await screen.findByRole("heading", { name: "Şifreniz güncellendi" });
    await waitFor(() => expect(successHeading).toHaveFocus());
    expect(sentBody).toEqual({ token: "reset-tok-abc", new_password: "Strong-New-Pass-1!" });
    expect(screen.getByRole("link", { name: "Giriş yap" })).toHaveAttribute("href", "/login");
  });

  it("transitions to expired and invalid states on terminal token error codes", async () => {
    server.use(
      http.post(`${API}/auth/reset-password`, () =>
        HttpResponse.json(fail("TOKEN_EXPIRED", "Expired"), { status: 400 }),
      ),
    );

    const user = userEvent.setup();
    const { unmount } = renderWithQuery(<ResetPasswordForm initialToken="exp-tok" />);
    await user.type(screen.getByLabelText("Yeni şifre"), "Strong-Pass-1!");
    await user.type(screen.getByLabelText("Yeni şifre (tekrar)"), "Strong-Pass-1!");
    await user.click(screen.getByRole("button", { name: "Şifreyi güncelle" }));

    const expiredHeading = await screen.findByRole("heading", { name: "Bağlantının süresi doldu" });
    await waitFor(() => expect(expiredHeading).toHaveFocus());
    expect(screen.getByRole("link", { name: "Yeni sıfırlama bağlantısı iste" })).toHaveAttribute(
      "href",
      "/forgot-password",
    );
    unmount();

    server.use(
      http.post(`${API}/auth/reset-password`, () =>
        HttpResponse.json(fail("INVALID_TOKEN", "Invalid"), { status: 400 }),
      ),
    );
    renderWithQuery(<ResetPasswordForm initialToken="bad-tok" />);
    await user.type(screen.getByLabelText("Yeni şifre"), "Strong-Pass-1!");
    await user.type(screen.getByLabelText("Yeni şifre (tekrar)"), "Strong-Pass-1!");
    await user.click(screen.getByRole("button", { name: "Şifreyi güncelle" }));

    const invalidHeading = await screen.findByRole("heading", {
      name: "Geçersiz sıfırlama bağlantısı",
    });
    await waitFor(() => expect(invalidHeading).toHaveFocus());
  });

  it("keeps the form and token on network failure so the user can retry", async () => {
    let attempts = 0;
    server.use(
      http.post(`${API}/auth/reset-password`, () => {
        attempts += 1;
        if (attempts === 1) return HttpResponse.error();
        return HttpResponse.json(ok({ status: "PASSWORD_RESET" }));
      }),
    );

    const user = userEvent.setup();
    renderWithQuery(<ResetPasswordForm initialToken="retry-tok" />);
    await user.type(screen.getByLabelText("Yeni şifre"), "Strong-Pass-1!");
    await user.type(screen.getByLabelText("Yeni şifre (tekrar)"), "Strong-Pass-1!");
    await user.click(screen.getByRole("button", { name: "Şifreyi güncelle" }));

    expect(await screen.findByRole("alert")).toHaveTextContent("Bağlantınız hâlâ geçerli");

    // Retrying submits the same preserved token and succeeds.
    await user.click(screen.getByRole("button", { name: "Şifreyi güncelle" }));
    const retriedHeading = await screen.findByRole("heading", { name: "Şifreniz güncellendi" });
    await waitFor(() => expect(retriedHeading).toHaveFocus());
    expect(attempts).toBe(2);
  });
});
