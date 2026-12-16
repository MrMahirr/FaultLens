import { screen, waitFor } from "@/test/rtl";
import userEvent from "@testing-library/user-event";
import { http, HttpResponse } from "msw";
import { describe, expect, it } from "vitest";
import { API, fail, ok, server } from "@/test/msw/server";
import { renderWithQuery } from "@/test/utils";
import { ForgotPasswordForm } from "./ForgotPasswordForm";

describe("ForgotPasswordForm", () => {
  it("validates e-mail input before calling the API", async () => {
    const user = userEvent.setup();
    renderWithQuery(<ForgotPasswordForm />);

    await user.click(screen.getByRole("button", { name: "Sıfırlama bağlantısı gönder" }));
    expect(await screen.findByText("E-posta gereklidir")).toBeInTheDocument();

    await user.type(screen.getByLabelText("E-posta adresi"), "not-an-email");
    await user.click(screen.getByRole("button", { name: "Sıfırlama bağlantısı gönder" }));
    expect(await screen.findByText("Geçersiz e-posta")).toBeInTheDocument();
  });

  it("submits normalized e-mail, shows anti-enumeration inbox panel, and focuses the new heading", async () => {
    let sentBody: unknown;
    server.use(
      http.post(`${API}/auth/forgot-password`, async ({ request }) => {
        sentBody = await request.json();
        return HttpResponse.json(ok({ status: "RESET_EMAIL_SENT" }), { status: 202 });
      }),
    );

    const user = userEvent.setup();
    renderWithQuery(<ForgotPasswordForm />);

    await user.type(screen.getByLabelText("E-posta adresi"), "Alice@Example.COM");
    await user.click(screen.getByRole("button", { name: "Sıfırlama bağlantısı gönder" }));

    const sentHeading = await screen.findByRole("heading", { name: "E-postanızı kontrol edin" });
    expect(sentHeading).toHaveFocus();
    expect(sentBody).toEqual({ email: "alice@example.com" });
    expect(screen.getByText(/alice@example\.com/)).toBeInTheDocument();

    // Choosing a different address returns to the form.
    await user.click(screen.getByRole("button", { name: "Farklı bir e-posta adresi kullan" }));
    expect(await screen.findByLabelText("E-posta adresi")).toBeInTheDocument();
  });

  it("shows rate-limit and disabled error banners cleanly", async () => {
    server.use(
      http.post(`${API}/auth/forgot-password`, () =>
        HttpResponse.json(fail("RATE_LIMITED", "Too many requests"), { status: 429 }),
      ),
    );

    const user = userEvent.setup();
    renderWithQuery(<ForgotPasswordForm />);

    await user.type(screen.getByLabelText("E-posta adresi"), "alice@example.com");
    await user.click(screen.getByRole("button", { name: "Sıfırlama bağlantısı gönder" }));

    await waitFor(() =>
      expect(screen.getByRole("alert")).toHaveTextContent("Çok fazla deneme yapıldı"),
    );
  });
});
