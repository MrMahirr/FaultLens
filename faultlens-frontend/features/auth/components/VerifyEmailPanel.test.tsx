import { screen, waitFor } from "@/test/rtl";
import userEvent from "@testing-library/user-event";
import { http, HttpResponse } from "msw";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { useAuthStore } from "@/features/auth/store/auth.store";
import { API, fail, ok, server } from "@/test/msw/server";
import { renderWithQuery } from "@/test/utils";
import { VerifyEmailPanel } from "./VerifyEmailPanel";

const replace = vi.fn();
vi.mock("next/navigation", () => ({ useRouter: () => ({ replace }) }));

function jwt(sub: string, username: string, roles: string[]) {
  const payload = Buffer.from(
    JSON.stringify({ sub, username, roles, exp: 9_999_999_999 }),
  ).toString("base64url");
  return `e30.${payload}.sig`;
}

const SESSION = () =>
  HttpResponse.json(
    ok({
      token: jwt("77", "ayse", ["ROLE_VIEWER"]),
      expires_at: "2026-12-16T00:00:00Z",
      must_change_password: false,
    }),
  );

async function submitPassword(password: string) {
  const user = userEvent.setup();
  await user.type(screen.getByLabelText("Şifre"), password);
  await user.click(screen.getByRole("button", { name: "E-postamı doğrula" }));
  return user;
}

describe("VerifyEmailPanel", () => {
  beforeEach(() => {
    replace.mockReset();
    useAuthStore.setState({ token: null, user: null });
    window.history.replaceState(null, "", "/verify-email");
  });

  afterEach(() => {
    vi.useRealTimers();
  });

  it("reads #token from the hash, clears it, needs the password, then signs in and redirects", async () => {
    let called = false;
    let sentBody: unknown;
    server.use(
      http.post(`${API}/auth/verify-email`, async ({ request }) => {
        called = true;
        sentBody = await request.json();
        return SESSION();
      }),
    );

    window.history.replaceState(null, "", "/verify-email#token=verify-secret-123");
    renderWithQuery(<VerifyEmailPanel />);

    // Hash cleared from the address bar and the endpoint is NOT called on page load.
    await waitFor(() => expect(window.location.hash).toBe(""));
    expect(called).toBe(false);
    const heading = screen.getByRole("heading", { name: "E-postanızı doğrulayın" });
    expect(heading).toHaveFocus();

    await submitPassword("Strong-Pass-1!");

    const verified = await screen.findByRole("heading", { name: "E-postanız doğrulandı" });
    await waitFor(() => expect(verified).toHaveFocus());
    expect(sentBody).toEqual({ token: "verify-secret-123", password: "Strong-Pass-1!" });
    expect(useAuthStore.getState().user).toEqual({
      username: "ayse",
      role: "VIEWER",
      mustChangePassword: false,
    });
    // Automatic redirect after ~1.2 s.
    await waitFor(() => expect(replace).toHaveBeenCalledWith("/dashboard"), { timeout: 3000 });
  });

  it("lets the user continue at once from the verified state", async () => {
    server.use(http.post(`${API}/auth/verify-email`, SESSION));
    renderWithQuery(<VerifyEmailPanel initialToken="tok" />);

    const user = await submitPassword("Strong-Pass-1!");
    await user.click(await screen.findByRole("button", { name: "Devam et" }));
    expect(replace).toHaveBeenCalledWith("/dashboard");
  });

  it("requires a password and never calls the API without one", async () => {
    let called = false;
    server.use(
      http.post(`${API}/auth/verify-email`, () => {
        called = true;
        return SESSION();
      }),
    );
    const user = userEvent.setup();
    renderWithQuery(<VerifyEmailPanel initialToken="tok" />);

    await user.click(screen.getByRole("button", { name: "E-postamı doğrula" }));
    expect(await screen.findByText("Şifre gereklidir")).toBeInTheDocument();
    expect(called).toBe(false);
  });

  it("keeps the ready state and the token after a wrong password, so the user can retry", async () => {
    const bodies: unknown[] = [];
    let attempt = 0;
    server.use(
      http.post(`${API}/auth/verify-email`, async ({ request }) => {
        bodies.push(await request.json());
        attempt += 1;
        return attempt === 1
          ? HttpResponse.json(fail("VERIFICATION_FAILED", "Verification failed"), { status: 400 })
          : SESSION();
      }),
    );
    renderWithQuery(<VerifyEmailPanel initialToken="tok" />);

    const user = await submitPassword("wrong-password");
    const input = screen.getByLabelText("Şifre");
    expect(
      await screen.findByText("Şifre doğrulanamadı. Kayıt sırasında belirlediğiniz şifreyi girin."),
    ).toBeInTheDocument();
    expect(input).toHaveAttribute("aria-invalid", "true");
    expect(input).toHaveFocus();
    expect(
      screen.getByText("Bu hesabı siz oluşturmadıysanız e-posta adresinizle yeniden kayıt olun."),
    ).toBeInTheDocument();
    expect(screen.queryByRole("heading", { name: "Geçersiz doğrulama bağlantısı" })).toBeNull();

    await user.clear(input);
    await user.type(input, "Right-Pass-1!");
    await user.click(screen.getByRole("button", { name: "E-postamı doğrula" }));
    expect(
      await screen.findByRole("heading", { name: "E-postanız doğrulandı" }),
    ).toBeInTheDocument();
    expect(bodies).toEqual([
      { token: "tok", password: "wrong-password" },
      { token: "tok", password: "Right-Pass-1!" },
    ]);
  });

  it.each([
    ["a server error", () => HttpResponse.json(fail("INTERNAL", "boom"), { status: 500 })],
    ["a network failure", () => HttpResponse.error()],
    ["a rate limit", () => HttpResponse.json(fail("RATE_LIMITED", "slow down"), { status: 429 })],
  ])("stays ready with a retryable banner on %s (token kept)", async (_name, respond) => {
    server.use(http.post(`${API}/auth/verify-email`, respond));
    renderWithQuery(<VerifyEmailPanel initialToken="tok" />);

    await submitPassword("Strong-Pass-1!");

    expect(await screen.findByRole("alert")).toBeInTheDocument();
    expect(screen.getByRole("button", { name: "E-postamı doğrula" })).toBeEnabled();
    expect(screen.queryByRole("heading", { name: "Geçersiz doğrulama bağlantısı" })).toBeNull();
  });

  it("maps only explicit token codes to a state; expired shows its text once and a resend form", async () => {
    let resendBody: unknown;
    server.use(
      http.post(`${API}/auth/verify-email`, () =>
        HttpResponse.json(fail("TOKEN_EXPIRED", "Verification link has expired"), { status: 400 }),
      ),
      http.post(`${API}/auth/resend-verification`, async ({ request }) => {
        resendBody = await request.json();
        return HttpResponse.json(ok({ status: "VERIFICATION_SENT" }), { status: 202 });
      }),
    );
    renderWithQuery(<VerifyEmailPanel initialToken="expired-token" />);

    const user = await submitPassword("Strong-Pass-1!");
    const heading = await screen.findByRole("heading", { name: "Bağlantının süresi doldu" });
    await waitFor(() => expect(heading).toHaveFocus());
    // The description appears exactly once (no banner duplicating the paragraph).
    expect(
      screen.getAllByText(
        "Bağlantının süresi doldu. Aşağıdan yeni bir doğrulama e-postası isteyin.",
      ),
    ).toHaveLength(1);
    expect(screen.queryByRole("alert")).toBeNull();

    // E-mail is required.
    await user.click(screen.getByRole("button", { name: "Yeniden gönder" }));
    expect(await screen.findByText("E-posta gereklidir")).toBeInTheDocument();

    await user.type(screen.getByLabelText("E-posta adresi"), "expired@example.test");
    await user.click(screen.getByRole("button", { name: "Yeniden gönder" }));
    expect(
      (
        await screen.findAllByText(
          "Bu adresle kayıtlı doğrulanmamış bir hesap varsa yeni bir bağlantı gönderdik.",
        )
      ).length,
    ).toBeGreaterThan(0);
    expect(resendBody).toEqual({ email: "expired@example.test" });

    // "Use a different address" goes back to an empty, focused field.
    await user.click(screen.getByRole("button", { name: "Farklı bir adres kullan" }));
    expect(screen.getByLabelText("E-posta adresi")).toHaveValue("");
    expect(screen.getByLabelText("E-posta adresi")).toHaveFocus();
  });

  it("shows the already-verified state with a sign-in link and a single copy of its text", async () => {
    server.use(
      http.post(`${API}/auth/verify-email`, () =>
        HttpResponse.json(fail("ALREADY_VERIFIED", "Email address is already verified"), {
          status: 400,
        }),
      ),
    );
    renderWithQuery(<VerifyEmailPanel initialToken="used-token" />);

    await submitPassword("Strong-Pass-1!");
    expect(
      await screen.findByRole("heading", { name: "E-postanız zaten doğrulanmış" }),
    ).toBeInTheDocument();
    expect(screen.getAllByText("E-postanız zaten doğrulanmış")).toHaveLength(1);
    expect(screen.getByRole("link", { name: "Giriş yap" })).toHaveAttribute("href", "/login");
  });

  it("shows the invalid state for INVALID_TOKEN", async () => {
    server.use(
      http.post(`${API}/auth/verify-email`, () =>
        HttpResponse.json(fail("INVALID_TOKEN", "invalid"), { status: 400 }),
      ),
    );
    renderWithQuery(<VerifyEmailPanel initialToken="bad" />);

    await submitPassword("Strong-Pass-1!");
    expect(
      await screen.findByRole("heading", { name: "Geçersiz doğrulama bağlantısı" }),
    ).toBeInTheDocument();
  });

  it("shows the missing-token state when opened without a token fragment", () => {
    renderWithQuery(<VerifyEmailPanel />);

    expect(screen.getByRole("heading", { name: "Doğrulama bağlantısı eksik" })).toBeInTheDocument();
    expect(screen.getByLabelText("E-posta adresi")).toBeInTheDocument();
  });

  it("does not auto-redirect under reduced motion; the Continue button is the only way on", async () => {
    const original = window.matchMedia;
    window.matchMedia = ((query: string) => ({
      matches: query.includes("prefers-reduced-motion"),
      media: query,
      addEventListener: () => {},
      removeEventListener: () => {},
    })) as unknown as typeof window.matchMedia;
    try {
      server.use(http.post(`${API}/auth/verify-email`, SESSION));
      renderWithQuery(<VerifyEmailPanel initialToken="tok" />);

      const user = await submitPassword("Strong-Pass-1!");
      expect(
        await screen.findByText("Çalışma alanınız hazır. Açmak için devam edin."),
      ).toBeVisible();
      await new Promise((resolve) => setTimeout(resolve, 1600));
      expect(replace).not.toHaveBeenCalled();

      await user.click(screen.getByRole("button", { name: "Devam et" }));
      expect(replace).toHaveBeenCalledWith("/dashboard");
    } finally {
      window.matchMedia = original;
    }
  });

  it("marks programmatically focused headings so they show no focus ring", () => {
    renderWithQuery(<VerifyEmailPanel initialToken="tok" />);
    const heading = screen.getByRole("heading", { name: "E-postanızı doğrulayın" });
    expect(heading).toHaveAttribute("tabindex", "-1");
    expect(heading).toHaveAttribute("data-focus-target");
  });
});
