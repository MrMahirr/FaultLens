import { screen, waitFor } from "@/test/rtl";
import userEvent from "@testing-library/user-event";
import { http, HttpResponse } from "msw";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { AUTH_CONFIG_QUERY_KEY } from "@/features/auth/api/useAuthConfig";
import { useAuthStore } from "@/features/auth/store/auth.store";
import { API, fail, ok, server } from "@/test/msw/server";
import { renderWithQuery, waitForQuerySettled } from "@/test/utils";
import { LoginForm } from "./LoginForm";
import { readPendingInvite, savePendingInvite } from "../lib/pendingInvite";

const push = vi.fn();
vi.mock("next/navigation", () => ({ useRouter: () => ({ push }) }));

/** Unsigned JWT whose payload carries stable identity and roles. */
function jwt(sub: string, username: string, roles: string[]) {
  const payload = Buffer.from(
    JSON.stringify({ sub, username, roles, exp: 9_999_999_999 }),
  ).toString("base64url");
  return `e30.${payload}.sig`;
}

async function submit(username: string, password: string) {
  const user = userEvent.setup();
  if (username) await user.type(screen.getByLabelText("Kullanıcı adı veya e-posta"), username);
  if (password) await user.type(screen.getByLabelText("Şifre"), password);
  await user.click(screen.getByRole("button", { name: /giriş yap/i }));
}

describe("LoginForm", () => {
  beforeEach(() => {
    push.mockReset();
    useAuthStore.setState({ token: null, user: null });
    server.use(
      http.get(`${API}/auth/config`, () =>
        HttpResponse.json(
          ok({ registration_enabled: false, google_enabled: false, password_reset_enabled: false }),
        ),
      ),
    );
  });

  it("validates the fields before calling the API", async () => {
    renderWithQuery(<LoginForm />);

    expect(screen.getByLabelText("Kullanıcı adı veya e-posta")).toHaveAttribute(
      "autocomplete",
      "username",
    );

    await submit("", "123");

    expect(await screen.findByText("Kullanıcı adı veya e-posta gereklidir")).toBeInTheDocument();
    expect(screen.getByText("Şifre en az 6 karakter olmalıdır")).toBeInTheDocument();
    expect(push).not.toHaveBeenCalled();
  });

  it("submits an e-mail address in the username field", async () => {
    let sentBody: unknown;
    server.use(
      http.post(`${API}/auth/login`, async ({ request }) => {
        sentBody = await request.json();
        return HttpResponse.json(
          ok({
            token: jwt("42", "mahir", ["ROLE_ADMIN"]),
            expires_at: "2026-11-05T10:00:00Z",
            must_change_password: false,
          }),
        );
      }),
    );
    renderWithQuery(<LoginForm />);

    await submit("mahir@example.com", "secret-pass");

    await waitFor(() => expect(push).toHaveBeenCalledWith("/dashboard"));
    expect(sentBody).toEqual({ username: "mahir@example.com", password: "secret-pass" });
  });

  it("logs in, stores the session from the token and opens the dashboard", async () => {
    let sentBody: unknown;
    server.use(
      http.post(`${API}/auth/login`, async ({ request }) => {
        sentBody = await request.json();
        return HttpResponse.json(
          ok({
            token: jwt("42", "mahir", ["ROLE_ADMIN"]),
            expires_at: "2026-11-05T10:00:00Z",
            must_change_password: false,
          }),
        );
      }),
    );
    renderWithQuery(<LoginForm />);

    await submit("mahir", "secret-pass");

    await waitFor(() => expect(push).toHaveBeenCalledWith("/dashboard"));
    expect(sentBody).toEqual({ username: "mahir", password: "secret-pass" });
    expect(useAuthStore.getState().user).toEqual({
      username: "mahir",
      role: "ADMIN",
      mustChangePassword: false,
    });
    expect(useAuthStore.getState().token).toBe(jwt("42", "mahir", ["ROLE_ADMIN"]));
  });

  it("returns to the invitation after signing in when one is waiting, by a fixed path", async () => {
    savePendingInvite("invite-secret");
    server.use(
      http.post(`${API}/auth/login`, () =>
        HttpResponse.json(
          ok({
            token: jwt("42", "mahir", ["ROLE_ADMIN"]),
            expires_at: "x",
            must_change_password: false,
          }),
        ),
      ),
    );
    renderWithQuery(<LoginForm />);

    await submit("mahir", "secret-pass");

    await waitFor(() => expect(push).toHaveBeenCalledWith("/invite"));
    // The token stays in sessionStorage, for the invitation page; it is not in the path.
    expect(readPendingInvite()).toBe("invite-secret");
    sessionStorage.clear();
  });

  it("sends a user with a bootstrap password to /change-password", async () => {
    server.use(
      http.post(`${API}/auth/login`, () =>
        HttpResponse.json(
          ok({ token: jwt("1", "admin", ["ADMIN"]), expires_at: "x", must_change_password: true }),
        ),
      ),
    );
    renderWithQuery(<LoginForm />);

    await submit("admin", "initial-pass");

    await waitFor(() => expect(push).toHaveBeenCalledWith("/change-password"));
    expect(useAuthStore.getState().user?.mustChangePassword).toBe(true);
  });

  it("shows the backend message on bad credentials and stays on the page", async () => {
    server.use(
      http.post(`${API}/auth/login`, () =>
        HttpResponse.json(fail("INVALID_CREDENTIALS", "Invalid username or password"), {
          status: 401,
        }),
      ),
    );
    renderWithQuery(<LoginForm />);

    await submit("admin", "wrong-pass");

    expect(await screen.findByText("Invalid username or password")).toBeInTheDocument();
    expect(push).not.toHaveBeenCalled();
    expect(useAuthStore.getState().token).toBeNull();
  });

  it("falls back to a Turkish message when the server sends none", async () => {
    server.use(http.post(`${API}/auth/login`, () => HttpResponse.error()));
    renderWithQuery(<LoginForm />);

    await submit("admin", "whatever-pass");

    expect(await screen.findByText("Geçersiz kullanıcı adı veya şifre")).toBeInTheDocument();
  });

  it("hides the register link when registration is disabled and shows it when enabled", async () => {
    const { client, unmount } = renderWithQuery(<LoginForm />);
    await waitForQuerySettled(client, AUTH_CONFIG_QUERY_KEY, "success");
    expect(screen.queryByRole("link", { name: "Kayıt ol" })).not.toBeInTheDocument();
    unmount();

    server.use(
      http.get(`${API}/auth/config`, () =>
        HttpResponse.json(
          ok({ registration_enabled: true, google_enabled: false, password_reset_enabled: true }),
        ),
      ),
    );
    renderWithQuery(<LoginForm />);
    const link = await screen.findByRole("link", { name: "Kayıt ol" });
    expect(link).toHaveAttribute("href", "/register");
    const forgotLink = await screen.findByRole("link", { name: "Şifremi unuttum" });
    expect(forgotLink).toHaveAttribute("href", "/forgot-password");
  });

  it("shows a neutral hint with a resend link after a failed sign-in (no unverified oracle)", async () => {
    server.use(
      http.post(`${API}/auth/login`, () =>
        HttpResponse.json(fail("AUTH_FAILED", "Invalid username or password"), { status: 401 }),
      ),
    );
    renderWithQuery(<LoginForm />);

    expect(screen.queryByText(/Yeni mi kayıt oldunuz/)).toBeNull();
    await submit("pending@example.com", "Strong-Pass-1!");

    expect(await screen.findByText("Invalid username or password")).toBeInTheDocument();
    expect(
      screen.getByText(
        /Yeni mi kayıt oldunuz\? Önce e-postanızdaki bağlantıyla hesabınızı doğrulayın\./,
      ),
    ).toBeInTheDocument();
    expect(
      screen.getByRole("link", { name: "Doğrulama e-postasını yeniden gönder" }),
    ).toHaveAttribute("href", "/verify-email");
  });

  it("hides the Google button when disabled or config fails, and renders it when googleEnabled is true", async () => {
    const { client: disabledClient, unmount } = renderWithQuery(<LoginForm />);
    await waitForQuerySettled(disabledClient, AUTH_CONFIG_QUERY_KEY, "success");
    expect(screen.queryByRole("link", { name: "Google ile devam et" })).not.toBeInTheDocument();
    unmount();

    server.use(http.get(`${API}/auth/config`, () => HttpResponse.error()));
    const failed = renderWithQuery(<LoginForm />);
    await waitForQuerySettled(failed.client, AUTH_CONFIG_QUERY_KEY, "error");
    expect(screen.queryByRole("link", { name: "Google ile devam et" })).not.toBeInTheDocument();
    failed.unmount();

    server.use(
      http.get(`${API}/auth/config`, () =>
        HttpResponse.json(
          ok({ registration_enabled: false, google_enabled: true, password_reset_enabled: false }),
        ),
      ),
    );
    renderWithQuery(<LoginForm />);
    const googleLink = await screen.findByRole("link", { name: "Google ile devam et" });
    expect(googleLink).toHaveAttribute("href", `${API}/auth/oauth2/authorize/google`);
  });
});
