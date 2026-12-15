import { beforeEach, describe, expect, it, vi } from "vitest";
import { act, fireEvent, render, screen } from "@/test/rtl";
import { signInAs } from "@/test/utils";
import { useUIStore } from "@/shared/store/ui.store";
import { clearLastUsedProject, setLastUsedProject } from "@/features/workspaces/hooks/lastProject";
import { Sidebar } from "./Sidebar";

let mockPath = "/logs";
vi.mock("next/navigation", () => ({ usePathname: () => mockPath }));

/** jsdom has no matchMedia; `desktop` decides whether the lg query matches. */
function mockViewport(desktop: boolean) {
  window.matchMedia = vi.fn().mockImplementation((query: string) => ({
    matches: query.includes("min-width: 1024px") ? desktop : false,
    media: query,
    addEventListener: vi.fn(),
    removeEventListener: vi.fn(),
  }));
}

describe("Sidebar", () => {
  beforeEach(() => {
    mockPath = "/logs";
    clearLastUsedProject();
    useUIStore.setState({ sidebarOpen: true, mobileNavOpen: false });
  });

  it("is an inert, off-screen drawer on phones until opened", () => {
    mockViewport(false);
    const { container } = render(<Sidebar />);
    const aside = container.querySelector("aside")!;
    expect(aside).toHaveAttribute("inert");
    expect(aside.className).toContain("-translate-x-full");

    act(() => useUIStore.getState().setMobileNavOpen(true));

    expect(aside).not.toHaveAttribute("inert");
    expect(aside).toHaveAttribute("aria-modal", "true");
    expect(screen.getByRole("link", { name: "Loglar" })).toHaveAttribute("aria-current", "page");
  });

  it("closes the drawer with Escape and with its close button", () => {
    mockViewport(false);
    render(<Sidebar />);

    act(() => useUIStore.getState().setMobileNavOpen(true));
    fireEvent.keyDown(document, { key: "Escape" });
    expect(useUIStore.getState().mobileNavOpen).toBe(false);

    act(() => useUIStore.getState().setMobileNavOpen(true));
    fireEvent.click(screen.getByRole("button", { name: "Menüyü kapat" }));
    expect(useUIStore.getState().mobileNavOpen).toBe(false);
  });

  it("stays a focusable rail with the width toggle on desktop", () => {
    mockViewport(true);
    const { container } = render(<Sidebar />);
    expect(container.querySelector("aside")).not.toHaveAttribute("inert");
    expect(screen.getByRole("button", { name: "Daralt" })).toBeInTheDocument();
    expect(screen.queryByRole("button", { name: "Menüyü kapat" })).not.toBeInTheDocument();
  });

  it("prefixes project links with the active project path while keeping account and workspace settings global", () => {
    mockViewport(true);
    mockPath = "/w/acme/p/api/logs";
    setLastUsedProject({ workspaceSlug: "acme", projectSlug: "api" });

    render(<Sidebar />);

    expect(screen.getByRole("link", { name: "Genel bakış" })).toHaveAttribute(
      "href",
      "/w/acme/p/api/dashboard",
    );
    expect(screen.getByRole("link", { name: "Loglar" })).toHaveAttribute(
      "href",
      "/w/acme/p/api/logs",
    );
    expect(screen.getByRole("link", { name: "Loglar" })).toHaveAttribute("aria-current", "page");
    expect(screen.getByRole("link", { name: "Kaynaklar" })).toHaveAttribute(
      "href",
      "/w/acme/p/api/sources",
    );
    expect(screen.getByRole("link", { name: "Çalışma alanı ayarları" })).toHaveAttribute(
      "href",
      "/w/acme/settings",
    );
    expect(screen.getByRole("link", { name: "Hesabım" })).toHaveAttribute("href", "/account");
  });

  it("shows the platform link to platform administrators only", () => {
    mockViewport(true);

    signInAs("VIEWER", "vera");
    const { unmount } = render(<Sidebar />);
    expect(screen.queryByRole("link", { name: "Platform" })).not.toBeInTheDocument();
    unmount();

    signInAs("ADMIN", "alice");
    render(<Sidebar />);
    expect(screen.getByRole("link", { name: "Platform" })).toHaveAttribute("href", "/platform");
  });

  it("marks the page the user is on, outside a project too", () => {
    mockViewport(true);
    mockPath = "/w/acme/settings/projects";

    render(<Sidebar />);

    expect(screen.getByRole("link", { name: "Çalışma alanı ayarları" })).toHaveAttribute(
      "aria-current",
      "page",
    );
    expect(screen.getByRole("link", { name: "Hesabım" })).not.toHaveAttribute("aria-current");
  });
});
