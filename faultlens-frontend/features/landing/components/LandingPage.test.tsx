import { screen } from "@/test/rtl";
import { http, HttpResponse } from "msw";
import { afterAll, beforeAll, describe, expect, it, vi } from "vitest";
import { AUTH_CONFIG_QUERY_KEY } from "@/features/auth/api/useAuthConfig";
import { API, ok, server } from "@/test/msw/server";
import { renderWithQuery, waitForQuerySettled } from "@/test/utils";
import { LandingPage } from "./LandingPage";

vi.mock("next/navigation", () => ({
  useRouter: () => ({ push: vi.fn(), replace: vi.fn(), refresh: vi.fn() }),
}));

describe("LandingPage registration CTAs", () => {
  const originalMatchMedia = window.matchMedia;

  beforeAll(() => {
    window.matchMedia = ((query: string) => ({
      matches: false,
      media: query,
      addEventListener: () => {},
      removeEventListener: () => {},
    })) as unknown as typeof window.matchMedia;
  });

  afterAll(() => {
    window.matchMedia = originalMatchMedia;
  });

  it("hides 'Kayıt ol' links after /auth/config settles with registration disabled or errors", async () => {
    server.use(
      http.get(`${API}/auth/config`, () =>
        HttpResponse.json(
          ok({ registration_enabled: false, google_enabled: false, password_reset_enabled: false }),
        ),
      ),
    );
    const disabled = renderWithQuery(<LandingPage />);
    await waitForQuerySettled(disabled.client, AUTH_CONFIG_QUERY_KEY, "success");
    expect(screen.getByRole("heading", { level: 1 })).toBeInTheDocument();
    expect(screen.queryByRole("link", { name: "Kayıt ol" })).not.toBeInTheDocument();
    const loginDisabled = screen.getByRole("link", { name: "Giriş yap" });
    expect(loginDisabled).toHaveAttribute("href", "/login");
    expect(loginDisabled).toHaveClass("btn-primary");
    expect(loginDisabled).not.toHaveClass("hidden");
    disabled.unmount();

    server.use(http.get(`${API}/auth/config`, () => HttpResponse.error()));
    const errored = renderWithQuery(<LandingPage />);
    await waitForQuerySettled(errored.client, AUTH_CONFIG_QUERY_KEY, "error");
    expect(screen.queryByRole("link", { name: "Kayıt ol" })).not.toBeInTheDocument();
    errored.unmount();
  });

  it("shows 'Kayıt ol' links and keeps 'Giriş yap' visible and primary across viewports when registration is enabled", async () => {
    server.use(
      http.get(`${API}/auth/config`, () =>
        HttpResponse.json(
          ok({ registration_enabled: true, google_enabled: true, password_reset_enabled: true }),
        ),
      ),
    );
    renderWithQuery(<LandingPage />);

    expect(screen.getByRole("heading", { level: 1 })).toBeInTheDocument();

    const registerLinks = await screen.findAllByRole("link", { name: "Kayıt ol" });
    expect(registerLinks.length).toBeGreaterThanOrEqual(3);
    for (const link of registerLinks) {
      expect(link).toHaveAttribute("href", "/register");
    }

    const loginLink = screen.getByRole("link", { name: "Giriş yap" });
    expect(loginLink).toHaveAttribute("href", "/login");
    expect(loginLink).toHaveClass("btn-primary");
    expect(loginLink).not.toHaveClass("hidden");
  });
});
