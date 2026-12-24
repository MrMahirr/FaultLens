import { screen, waitFor, within } from "@/test/rtl";
import userEvent from "@testing-library/user-event";
import { http, HttpResponse } from "msw";
import { beforeEach, describe, expect, it } from "vitest";
import { AUTH_CONFIG_QUERY_KEY } from "@/features/auth/api/useAuthConfig";
import { API, fail, ok, server } from "@/test/msw/server";
import { renderWithQuery, waitForQuerySettled } from "@/test/utils";
import { RegisterForm } from "./RegisterForm";

describe("RegisterForm", () => {
  beforeEach(() => {
    localStorage.clear();
    server.use(
      http.get(`${API}/auth/config`, () =>
        HttpResponse.json(
          ok({ registration_enabled: true, google_enabled: false, password_reset_enabled: true }),
        ),
      ),
    );
  });
  it("exposes accessible labels, autocomplete attributes, and visible password rules", () => {
    renderWithQuery(<RegisterForm />);

    expect(screen.getByLabelText("Kullanıcı adı")).toHaveAttribute("autocomplete", "username");
    expect(screen.getByLabelText("E-posta")).toHaveAttribute("autocomplete", "email");
    expect(screen.getByLabelText("Şifre")).toHaveAttribute("autocomplete", "new-password");
    expect(screen.getByLabelText("Şifre (tekrar)")).toHaveAttribute("autocomplete", "new-password");
    expect(screen.getByText("En az 8 karakter")).toBeInTheDocument();
    expect(screen.getByText("En fazla 72 bayt (UTF-8)")).toBeInTheDocument();
  });

  it("rejects reserved usernames, missing company workspace names, and Turkish passwords over 72 bytes", async () => {
    const user = userEvent.setup();
    renderWithQuery(<RegisterForm />);

    await user.click(screen.getByRole("radio", { name: /Firma/i }));
    await user.type(screen.getByLabelText("Kullanıcı adı"), "admin");
    await user.type(screen.getByLabelText("E-posta"), "test@example.com");
    await user.type(screen.getByLabelText("Şifre"), "ş".repeat(40));
    await user.type(screen.getByLabelText("Şifre (tekrar)"), "ş".repeat(40));
    await user.click(screen.getByRole("button", { name: "Hesap oluştur" }));

    expect(
      await screen.findByText("Firma hesapları için çalışma alanı adı gereklidir"),
    ).toBeInTheDocument();
    expect(screen.getByText("Bu kullanıcı adı sistem için ayrılmış")).toBeInTheDocument();
    expect(screen.getByText("Şifre en fazla 72 bayt (UTF-8) olabilir")).toBeInTheDocument();
  });

  it("registers a company account, transitions to check-email state, and supports resend", async () => {
    let registerBody: unknown;
    let resendBody: unknown;
    server.use(
      http.post(`${API}/auth/register`, async ({ request }) => {
        registerBody = await request.json();
        return HttpResponse.json(ok({ status: "VERIFICATION_SENT" }), { status: 202 });
      }),
      http.post(`${API}/auth/resend-verification`, async ({ request }) => {
        resendBody = await request.json();
        return HttpResponse.json(ok({ status: "VERIFICATION_SENT" }), { status: 202 });
      }),
    );

    const user = userEvent.setup();
    renderWithQuery(<RegisterForm />);

    await user.click(screen.getByRole("radio", { name: /Firma/i }));
    await user.type(screen.getByLabelText("Firma / çalışma alanı adı"), "Acme Tech");
    await user.type(screen.getByLabelText("Kullanıcı adı"), "Alice.Dev");
    await user.type(screen.getByLabelText("E-posta"), "Alice@Acme.Test");
    await user.type(screen.getByLabelText("Şifre"), "Strong-Pass-1!");
    await user.type(screen.getByLabelText("Şifre (tekrar)"), "Strong-Pass-1!");
    await user.click(screen.getByRole("button", { name: "Hesap oluştur" }));

    expect(await screen.findByText("E-postanızı kontrol edin")).toBeInTheDocument();
    expect(registerBody).toEqual({
      username: "alice.dev",
      email: "alice@acme.test",
      password: "Strong-Pass-1!",
      account_type: "COMPANY",
      workspace_name: "Acme Tech",
    });
    expect(registerBody).not.toHaveProperty("locale");

    await user.click(screen.getByRole("button", { name: "Doğrulama e-postasını yeniden gönder" }));
    expect(
      (await screen.findAllByText("Doğrulama e-postası yeniden gönderildi.")).length,
    ).toBeGreaterThan(0);
    expect(resendBody).toEqual({ email: "alice@acme.test" });
  });

  it("sends the language only when the user explicitly chose one on this device", async () => {
    localStorage.setItem("fl-locale-explicit", "1");
    let registerBody: unknown;
    server.use(
      http.post(`${API}/auth/register`, async ({ request }) => {
        registerBody = await request.json();
        return HttpResponse.json(ok({ status: "VERIFICATION_SENT" }), { status: 202 });
      }),
    );

    const user = userEvent.setup();
    renderWithQuery(<RegisterForm />);
    await user.type(screen.getByLabelText("Kullanıcı adı"), "bob.dev");
    await user.type(screen.getByLabelText("E-posta"), "bob@acme.test");
    await user.type(screen.getByLabelText("Şifre"), "Strong-Pass-1!");
    await user.type(screen.getByLabelText("Şifre (tekrar)"), "Strong-Pass-1!");
    await user.click(screen.getByRole("button", { name: "Hesap oluştur" }));

    await screen.findByText("E-postanızı kontrol edin");
    expect(registerBody).toMatchObject({ username: "bob.dev", locale: "tr" });
  });

  it("binds 409 USERNAME_TAKEN directly to the username field", async () => {
    server.use(
      http.post(`${API}/auth/register`, () =>
        HttpResponse.json(fail("USERNAME_TAKEN", "Username is already taken"), { status: 409 }),
      ),
    );

    const user = userEvent.setup();
    renderWithQuery(<RegisterForm />);

    await user.type(screen.getByLabelText("Kullanıcı adı"), "taken.user");
    await user.type(screen.getByLabelText("E-posta"), "taken@example.com");
    await user.type(screen.getByLabelText("Şifre"), "Strong-Pass-1!");
    await user.type(screen.getByLabelText("Şifre (tekrar)"), "Strong-Pass-1!");
    await user.click(screen.getByRole("button", { name: "Hesap oluştur" }));

    await waitFor(() =>
      expect(screen.getByText("Bu kullanıcı adı zaten kullanılıyor.")).toBeInTheDocument(),
    );
    expect(screen.getByLabelText("Kullanıcı adı")).toHaveAttribute("aria-invalid", "true");
    expect(screen.getByLabelText("Kullanıcı adı")).toHaveFocus();
  });
  it("moves selection AND focus with arrow keys, Home and End in the account type radiogroup", async () => {
    const user = userEvent.setup();
    renderWithQuery(<RegisterForm />);

    const personal = screen.getByRole("radio", { name: /Bireysel/i });
    const company = screen.getByRole("radio", { name: /Firma/i });
    expect(personal).toHaveAttribute("aria-checked", "true");
    expect(personal).toHaveAttribute("aria-describedby");

    personal.focus();
    await user.keyboard("{ArrowRight}");
    expect(company).toHaveAttribute("aria-checked", "true");
    expect(company).toHaveFocus();

    await user.keyboard("{Home}");
    expect(personal).toHaveAttribute("aria-checked", "true");
    expect(personal).toHaveFocus();

    await user.keyboard("{End}");
    expect(company).toHaveAttribute("aria-checked", "true");
    expect(company).toHaveFocus();

    await user.keyboard("{ArrowLeft}");
    expect(personal).toHaveFocus();
  });

  it("uses autocomplete=off for the personal workspace name and organization for company", async () => {
    const user = userEvent.setup();
    renderWithQuery(<RegisterForm />);

    expect(screen.getByLabelText(/Çalışma alanı adı/)).toHaveAttribute("autocomplete", "off");
    await user.click(screen.getByRole("radio", { name: /Firma/i }));
    expect(screen.getByLabelText("Firma / çalışma alanı adı")).toHaveAttribute(
      "autocomplete",
      "organization",
    );
  });

  it("describes the password only by its rules list, with met / not met text per rule", async () => {
    const user = userEvent.setup();
    renderWithQuery(<RegisterForm />);

    const password = screen.getByLabelText("Şifre");
    const rules = screen.getByRole("list", { name: "Şifre kuralları" });
    expect(password.getAttribute("aria-describedby")).toBe(rules.id);

    await user.type(password, "abcdefgh");
    const lengthRule = within(rules).getByText("En az 8 karakter").closest("li");
    expect(lengthRule).toHaveTextContent("(karşılandı)");
    const digitRule = within(rules).getByText("Rakam").closest("li");
    expect(digitRule).toHaveTextContent("(karşılanmadı)");
  });

  it("keeps the show-password label constant and exposes its state via aria-pressed", async () => {
    const user = userEvent.setup();
    renderWithQuery(<RegisterForm />);

    const toggle = screen.getAllByRole("button", { name: "Şifreyi göster" })[0];
    expect(toggle).toHaveAttribute("aria-pressed", "false");
    await user.click(toggle);
    expect(screen.getAllByRole("button", { name: "Şifreyi göster" })[0]).toHaveAttribute(
      "aria-pressed",
      "true",
    );
  });

  it("moves focus to the check-your-inbox heading and announces resend once through one live node", async () => {
    server.use(
      http.post(`${API}/auth/register`, () =>
        HttpResponse.json(ok({ status: "VERIFICATION_SENT" }), { status: 202 }),
      ),
      http.post(`${API}/auth/resend-verification`, () =>
        HttpResponse.json(ok({ status: "VERIFICATION_SENT" }), { status: 202 }),
      ),
    );
    const user = userEvent.setup();
    renderWithQuery(<RegisterForm />);

    await user.type(screen.getByLabelText("Kullanıcı adı"), "bob.dev");
    await user.type(screen.getByLabelText("E-posta"), "bob@example.test");
    await user.type(screen.getByLabelText("Şifre"), "Strong-Pass-1!");
    await user.type(screen.getByLabelText("Şifre (tekrar)"), "Strong-Pass-1!");
    await user.click(screen.getByRole("button", { name: "Hesap oluştur" }));

    const heading = await screen.findByRole("heading", { name: "E-postanızı kontrol edin" });
    await waitFor(() => expect(heading).toHaveFocus());

    const resend = screen.getByRole("button", { name: "Doğrulama e-postasını yeniden gönder" });
    await user.click(resend);
    await screen.findAllByText("Doğrulama e-postası yeniden gönderildi.");

    // One persistent polite live node carries the announcement; the wrapper is not live.
    const live = screen.getAllByRole("status").filter((node) => node.textContent);
    expect(live).toHaveLength(1);
    expect(live[0]).toHaveTextContent("Doğrulama e-postası yeniden gönderildi.");
    // The button stays focusable (aria-disabled) during the cooldown and ignores clicks.
    expect(resend).toHaveAttribute("aria-disabled", "true");
    expect(resend).not.toBeDisabled();
  });

  it("hides the Google button when googleEnabled is false or config fails, and shows it when enabled", async () => {
    const { client: disabledClient, unmount } = renderWithQuery(<RegisterForm />);
    await waitForQuerySettled(disabledClient, AUTH_CONFIG_QUERY_KEY, "success");
    expect(screen.queryByRole("link", { name: "Google ile devam et" })).not.toBeInTheDocument();
    unmount();

    server.use(http.get(`${API}/auth/config`, () => HttpResponse.error()));
    const failed = renderWithQuery(<RegisterForm />);
    await waitForQuerySettled(failed.client, AUTH_CONFIG_QUERY_KEY, "error");
    expect(screen.queryByRole("link", { name: "Google ile devam et" })).not.toBeInTheDocument();
    failed.unmount();

    server.use(
      http.get(`${API}/auth/config`, () =>
        HttpResponse.json(
          ok({ registration_enabled: true, google_enabled: true, password_reset_enabled: true }),
        ),
      ),
    );
    renderWithQuery(<RegisterForm />);
    const googleLink = await screen.findByRole("link", { name: "Google ile devam et" });
    expect(googleLink).toHaveAttribute("href", `${API}/auth/oauth2/authorize/google`);
  });
});
