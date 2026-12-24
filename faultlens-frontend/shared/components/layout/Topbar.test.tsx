import { http, HttpResponse } from "msw";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { screen } from "@/test/rtl";
import { API, ok, server } from "@/test/msw/server";
import { renderWithQuery, signInAs } from "@/test/utils";
import { clearLastUsedProject } from "@/features/workspaces/hooks/lastProject";
import { Topbar } from "./Topbar";

let mockPath = "/account";
vi.mock("next/navigation", () => ({
  usePathname: () => mockPath,
  useRouter: () => ({ push: vi.fn(), replace: vi.fn() }),
  useSearchParams: () => new URLSearchParams(),
}));

describe("Topbar breadcrumb", () => {
  beforeEach(() => {
    // jsdom has no matchMedia (the preference menus read the OS colour scheme).
    window.matchMedia = vi.fn().mockImplementation((query: string) => ({
      matches: false,
      media: query,
      addEventListener: vi.fn(),
      removeEventListener: vi.fn(),
    }));
    clearLastUsedProject();
    signInAs("ADMIN", "alice");
    server.use(
      http.get(`${API}/workspaces`, () => HttpResponse.json(ok([]))),
      http.get(`${API}/settings/language`, () => HttpResponse.json(ok({ language: "tr" }))),
    );
  });

  it.each([
    ["/account", "Hesabım"],
    ["/platform", "Platform"],
    ["/w/acme/settings", "Çalışma alanı ayarları"],
    ["/w/acme/settings/projects", "Çalışma alanı ayarları"],
  ])("names %s", (path, label) => {
    mockPath = path;
    renderWithQuery(<Topbar />);

    expect(screen.getByRole("navigation", { name: "Konum" })).toHaveTextContent(label);
  });

  it("names a workspace's own page, not the route prefix", () => {
    mockPath = "/w/acme";
    renderWithQuery(<Topbar />);

    const trail = screen.getByRole("navigation", { name: "Konum" });
    expect(trail).toHaveTextContent("Çalışma alanı");
    expect(trail).not.toHaveTextContent(/(^|\/)w(\/|$)/);
    expect(trail).not.toHaveTextContent("ayarları");
  });

  it.each([
    ["/w/acme/p/api/logs/groups", "Loglar/Hata grupları"],
    ["/w/acme/p/api/logs/groups/3", "Loglar/Hata grupları/#3"],
    ["/w/acme/p/api/api-keys", "API anahtarları"],
    ["/w/acme/p/api/sources/7", "Kaynaklar/7"],
  ])("never leaks raw segments on %s", (path, label) => {
    mockPath = path;
    renderWithQuery(<Topbar />);

    const nav = screen.getByRole("navigation", { name: "Konum" });
    expect(nav.textContent?.replace(/\s/g, "")).toContain(label.replace(/\s/g, ""));
    expect(nav).not.toHaveTextContent("groups");
  });

  it("survives an address with a stray percent sign instead of crashing the page", () => {
    // /logs/%E0%A4%A is not valid percent-encoding: decodeURIComponent throws on it.
    mockPath = "/w/acme/p/api/logs/%E0%A4%A";

    renderWithQuery(<Topbar />);

    expect(screen.getByRole("navigation", { name: "Konum" })).toHaveTextContent("%E0%A4%A");
  });
});
