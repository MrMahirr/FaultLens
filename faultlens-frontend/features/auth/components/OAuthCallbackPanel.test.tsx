import { StrictMode } from "react";
import { screen, waitFor } from "@/test/rtl";
import { http, HttpResponse } from "msw";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { SESSION_COOKIE, useAuthStore } from "@/features/auth/store/auth.store";
import { Endpoints } from "@/shared/api/endpoints";
import { API, fail, ok, server } from "@/test/msw/server";
import { renderWithQuery } from "@/test/utils";
import { savePendingInvite } from "../lib/pendingInvite";
import {
  KNOWN_OAUTH_ERROR_CODES,
  OAuthCallbackPanel,
  type OAuthErrorCode,
} from "./OAuthCallbackPanel";

const replace = vi.fn();

vi.mock("next/navigation", () => ({
  useRouter: () => ({ replace }),
  useSearchParams: () => new URLSearchParams(window.location.search),
}));

function jwt(sub: string, username: string, roles: string[]) {
  const payload = Buffer.from(
    JSON.stringify({ sub, username, roles, exp: 9_999_999_999 }),
  ).toString("base64url");
  return `e30.${payload}.sig`;
}

interface ErrorExpectation {
  title: string;
  descSnippet: RegExp;
  href: string;
  ctaLabel: string;
  forbidsGoogleRetry?: boolean;
}

const ERROR_EXPECTATIONS: Record<OAuthErrorCode, ErrorExpectation> = {
  LINK_REQUIRED: {
    title: "Önce şifrenizle giriş yapın",
    descSnippet: /Bu e-postayla zaten bir hesap var/,
    href: "/login",
    ctaLabel: "Şifreyle giriş yap",
  },
  ACCOUNT_MANAGED: {
    title: "Hesabınız firmanız tarafından yönetiliyor",
    descSnippet: /çalışma alanı yöneticinizle/,
    href: "/login",
    ctaLabel: "Giriş sayfasına dön",
  },
  GOOGLE_EMAIL_UNVERIFIED: {
    title: "Google e-postanız doğrulanmamış",
    descSnippet: /e-posta adresinin doğrulanmış/,
    href: Endpoints.AUTH.OAUTH_GOOGLE,
    ctaLabel: "Google ile tekrar dene",
  },
  REGISTRATION_DISABLED: {
    title: "Kayıt şu anda kapalı",
    descSnippet: /yeni hesap oluşturma devre dışı/,
    href: "/login",
    ctaLabel: "Giriş sayfasına dön",
  },
  ACCOUNT_DISABLED: {
    title: "Hesabınız etkin değil",
    descSnippet: /şu anda devre dışı/,
    href: "/login",
    ctaLabel: "Giriş sayfasına dön",
  },
  OAUTH_FAILED: {
    title: "Google ile giriş tamamlanamadı",
    descSnippet: /Oturum doğrulanırken beklenmeyen/,
    href: Endpoints.AUTH.OAUTH_GOOGLE,
    ctaLabel: "Google ile tekrar dene",
  },
  OAUTH_CANCELLED: {
    title: "Google girişi iptal edildi",
    descSnippet: /tamamlanmadan kapatıldı/,
    href: Endpoints.AUTH.OAUTH_GOOGLE,
    ctaLabel: "Google ile tekrar dene",
  },
  OAUTH_UNAVAILABLE: {
    title: "Google girişi şu anda kullanılamıyor",
    descSnippet: /geçici olarak ulaşılamıyor/,
    href: "/login",
    ctaLabel: "Şifreyle giriş yap",
  },
  RATE_LIMITED: {
    title: "Çok fazla deneme yapıldı",
    descSnippet: /biraz bekleyip tekrar deneyin/,
    href: "/login",
    ctaLabel: "Giriş sayfasına dön",
  },
  IDENTITY_IN_USE: {
    title: "Bu Google hesabı başka bir hesapta kullanılıyor",
    descSnippet: /başka bir FaultLens hesabına bağlı/,
    href: "/login",
    ctaLabel: "Giriş sayfasına dön",
    forbidsGoogleRetry: true,
  },
  IDENTITY_ALREADY_LINKED: {
    title: "Hesabınıza zaten Google bağlı",
    descSnippet: /bağlı bir Google kimliği bulunuyor/,
    href: "/login",
    ctaLabel: "Giriş sayfasına dön",
    forbidsGoogleRetry: true,
  },
};

describe("OAuthCallbackPanel", () => {
  beforeEach(() => {
    replace.mockReset();
    useAuthStore.setState({ token: null, user: null });
    document.cookie = `${SESSION_COOKIE}=; path=/; expires=Thu, 01 Jan 1970 00:00:01 GMT;`;
    window.history.replaceState(null, "", "/auth/callback");
  });

  it("bootstraps the session via /auth/refresh and redirects existing users to /dashboard", async () => {
    let refreshCount = 0;
    const token = jwt("42", "ayse.g", ["ROLE_VIEWER"]);
    server.use(
      http.post(`${API}/auth/refresh`, () => {
        refreshCount += 1;
        return HttpResponse.json(
          ok({ token, expires_at: "2026-12-30T00:00:00Z", must_change_password: false }),
        );
      }),
    );

    renderWithQuery(<OAuthCallbackPanel />);

    const status = screen.getByRole("status");
    expect(status).toHaveTextContent("Oturumunuz hazırlanıyor");
    expect(status).not.toHaveAttribute("aria-busy");

    await waitFor(() => expect(replace).toHaveBeenCalledWith("/dashboard"));
    expect(refreshCount).toBe(1);
    expect(useAuthStore.getState().token).toBe(token);
    expect(useAuthStore.getState().user).toEqual({
      username: "ayse.g",
      role: "VIEWER",
      mustChangePassword: false,
    });
    expect(document.cookie).toContain(`${SESSION_COOKIE}=`);
  });

  it("scrubs ?new=1 from the address bar BEFORE issuing /auth/refresh and redirects to /onboarding", async () => {
    let searchDuringRefresh: string | null = null;
    const token = jwt("99", "new.google", ["ROLE_VIEWER"]);
    server.use(
      http.post(`${API}/auth/refresh`, () => {
        searchDuringRefresh = window.location.search;
        return HttpResponse.json(
          ok({ token, expires_at: "2026-12-30T00:00:00Z", must_change_password: false }),
        );
      }),
    );

    window.history.replaceState(null, "", "/auth/callback?new=1");
    renderWithQuery(<OAuthCallbackPanel />);

    await waitFor(() => expect(replace).toHaveBeenCalledWith("/onboarding"));
    expect(searchDuringRefresh).toBe("");
    expect(window.location.search).toBe("");
    expect(useAuthStore.getState().user?.username).toBe("new.google");
  });

  it("returns to a waiting invitation before onboarding, also for a brand-new Google account", async () => {
    const token = jwt("77", "new.google", ["ROLE_VIEWER"]);
    savePendingInvite("invite-secret");
    server.use(
      http.post(`${API}/auth/refresh`, () =>
        HttpResponse.json(
          ok({ token, expires_at: "2026-12-30T00:00:00Z", must_change_password: false }),
        ),
      ),
    );

    window.history.replaceState(null, "", "/auth/callback?new=1");
    renderWithQuery(<OAuthCallbackPanel />);

    await waitFor(() => expect(replace).toHaveBeenCalledWith("/invite"));
    expect(replace).not.toHaveBeenCalledWith("/onboarding");
    sessionStorage.clear();
  });

  it("redirects to /change-password when must_change_password is true", async () => {
    const token = jwt("55", "forced.user", ["ROLE_VIEWER"]);
    server.use(
      http.post(`${API}/auth/refresh`, () =>
        HttpResponse.json(
          ok({ token, expires_at: "2026-12-30T00:00:00Z", must_change_password: true }),
        ),
      ),
    );

    window.history.replaceState(null, "", "/auth/callback?new=1");
    renderWithQuery(<OAuthCallbackPanel />);

    await waitFor(() => expect(replace).toHaveBeenCalledWith("/change-password"));
    expect(useAuthStore.getState().user?.mustChangePassword).toBe(true);
  });

  it("handles already signed-in users arriving without an error by refreshing and routing to /dashboard", async () => {
    const oldToken = jwt("12", "mahir", ["ROLE_ADMIN"]);
    const freshToken = jwt("12", "mahir", ["ROLE_ADMIN"]);
    useAuthStore.setState({
      token: oldToken,
      user: { username: "mahir", email: "mahir@example.com", role: "ADMIN" },
    });

    server.use(
      http.post(`${API}/auth/refresh`, () =>
        HttpResponse.json(
          ok({
            token: freshToken,
            expires_at: "2026-12-30T00:00:00Z",
            must_change_password: false,
          }),
        ),
      ),
    );

    renderWithQuery(<OAuthCallbackPanel />);

    await waitFor(() => expect(replace).toHaveBeenCalledWith("/dashboard"));
    expect(useAuthStore.getState().token).toBe(freshToken);
    expect(useAuthStore.getState().user).toEqual({
      username: "mahir",
      email: "mahir@example.com",
      role: "ADMIN",
      mustChangePassword: false,
    });
  });

  it("issues only a single /auth/refresh request and redirect under React StrictMode", async () => {
    let refreshCount = 0;
    const token = jwt("77", "strict.user", ["ROLE_VIEWER"]);
    server.use(
      http.post(`${API}/auth/refresh`, () => {
        refreshCount += 1;
        return HttpResponse.json(
          ok({ token, expires_at: "2026-12-30T00:00:00Z", must_change_password: false }),
        );
      }),
    );

    window.history.replaceState(null, "", "/auth/callback?new=1");
    renderWithQuery(
      <StrictMode>
        <OAuthCallbackPanel />
      </StrictMode>,
    );

    await waitFor(() => expect(replace).toHaveBeenCalledWith("/onboarding"));
    expect(refreshCount).toBe(1);
    expect(replace).toHaveBeenCalledTimes(1);
  });

  it("shows OAUTH_FAILED and focuses the heading when /auth/refresh fails", async () => {
    server.use(
      http.post(`${API}/auth/refresh`, () =>
        HttpResponse.json(fail("AUTH_FAILED", "No refresh cookie"), { status: 401 }),
      ),
    );

    renderWithQuery(<OAuthCallbackPanel />);

    const heading = await screen.findByRole("heading", {
      name: "Google ile giriş tamamlanamadı",
    });
    await waitFor(() => expect(heading).toHaveFocus());
    expect(screen.queryByRole("alert")).not.toBeInTheDocument();
    expect(replace).not.toHaveBeenCalled();
    expect(screen.getByRole("link", { name: "Google ile tekrar dene" })).toHaveAttribute(
      "href",
      Endpoints.AUTH.OAUTH_GOOGLE,
    );
    expect(screen.getByRole("link", { name: "Şifreyle giriş yap" })).toHaveAttribute(
      "href",
      "/login",
    );
  });

  it("keeps the test expectation table in exact set equality with KNOWN_OAUTH_ERROR_CODES", () => {
    expect(new Set(Object.keys(ERROR_EXPECTATIONS))).toEqual(new Set(KNOWN_OAUTH_ERROR_CODES));
  });

  it.each(KNOWN_OAUTH_ERROR_CODES.map((code) => [code, ERROR_EXPECTATIONS[code]] as const))(
    "scrubs ?error=%s, never calls /auth/refresh, focuses heading, and renders actionable copy",
    async (code, expected) => {
      let refreshCalled = false;
      server.use(
        http.post(`${API}/auth/refresh`, () => {
          refreshCalled = true;
          return HttpResponse.json(ok({ token: "nope" }));
        }),
      );

      window.history.replaceState(null, "", `/auth/callback?error=${code}`);
      renderWithQuery(<OAuthCallbackPanel />);

      await waitFor(() => expect(window.location.search).toBe(""));
      const heading = await screen.findByRole("heading", { name: expected.title });
      await waitFor(() => expect(heading).toHaveFocus());
      expect(screen.getByText(expected.descSnippet)).toBeInTheDocument();
      expect(screen.getByRole("link", { name: expected.ctaLabel })).toHaveAttribute(
        "href",
        expected.href,
      );
      expect(refreshCalled).toBe(false);
      // Error view relies on heading focus rather than a redundant alert live region.
      expect(screen.queryByRole("alert")).not.toBeInTheDocument();
      if (expected.forbidsGoogleRetry) {
        expect(
          screen.queryByRole("link", { name: "Google ile tekrar dene" }),
        ).not.toBeInTheDocument();
      }
    },
  );

  it.each(["TOTALLY_UNKNOWN_CODE", ""])(
    "falls back to a generic message for unknown or empty ?error=%j without calling /auth/refresh",
    async (rawError) => {
      let refreshCalled = false;
      server.use(
        http.post(`${API}/auth/refresh`, () => {
          refreshCalled = true;
          return HttpResponse.json(ok({ token: "nope" }));
        }),
      );

      window.history.replaceState(null, "", `/auth/callback?error=${rawError}`);
      renderWithQuery(<OAuthCallbackPanel />);

      await waitFor(() => expect(window.location.search).toBe(""));
      const heading = await screen.findByRole("heading", { name: "Giriş tamamlanamadı" });
      await waitFor(() => expect(heading).toHaveFocus());
      expect(screen.getByText(/Beklenmeyen bir hata oluştu/)).toBeInTheDocument();
      expect(refreshCalled).toBe(false);
    },
  );

  it.each(["IDENTITY_IN_USE", "IDENTITY_ALREADY_LINKED"] as const)(
    "offers only 'Hesap ayarlarına dön' (never Google retry) for persisted users on %s",
    async (code) => {
      useAuthStore.setState({ token: null, user: { username: "mahir", role: "ADMIN" } });
      window.history.replaceState(null, "", `/auth/callback?error=${code}`);
      renderWithQuery(<OAuthCallbackPanel />);

      await waitFor(() => expect(window.location.search).toBe(""));
      const link = await screen.findByRole("link", { name: "Hesap ayarlarına dön" });
      expect(link).toHaveAttribute("href", "/account?tab=account");
      expect(
        screen.queryByRole("link", { name: "Google ile tekrar dene" }),
      ).not.toBeInTheDocument();
      expect(screen.queryByRole("link", { name: "Giriş sayfasına dön" })).not.toBeInTheDocument();
    },
  );

  it("offers 'Hesap ayarlarına dön' alongside login when a persisted user hits a non-link error", async () => {
    useAuthStore.setState({ token: null, user: { username: "mahir", role: "ADMIN" } });
    window.history.replaceState(null, "", "/auth/callback?error=OAUTH_CANCELLED");
    renderWithQuery(<OAuthCallbackPanel />);

    await waitFor(() => expect(window.location.search).toBe(""));
    expect(await screen.findByRole("link", { name: "Hesap ayarlarına dön" })).toHaveAttribute(
      "href",
      "/account?tab=account",
    );
    expect(screen.getByRole("link", { name: "Giriş sayfasına dön" })).toHaveAttribute(
      "href",
      "/login",
    );
  });
});
