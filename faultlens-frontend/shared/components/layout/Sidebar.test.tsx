import { http, HttpResponse } from "msw";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { act, fireEvent, screen } from "@/test/rtl";
import { renderWithQuery, signInAs } from "@/test/utils";
import { API, ok, server } from "@/test/msw/server";
import { WORKSPACES_WIRE } from "@/features/workspaces/components/workspaceFixtures";
import { useUIStore } from "@/shared/store/ui.store";
import { Modal } from "@/shared/components/ui/Modal";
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
    server.use(http.get(`${API}/workspaces`, () => HttpResponse.json(ok(WORKSPACES_WIRE))));
  });

  it("is an inert, off-screen drawer on phones until opened", () => {
    mockViewport(false);
    const { container } = renderWithQuery(<Sidebar />);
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
    renderWithQuery(<Sidebar />);

    act(() => useUIStore.getState().setMobileNavOpen(true));
    fireEvent.keyDown(document, { key: "Escape" });
    expect(useUIStore.getState().mobileNavOpen).toBe(false);

    act(() => useUIStore.getState().setMobileNavOpen(true));
    fireEvent.click(screen.getByRole("button", { name: "Menüyü kapat" }));
    expect(useUIStore.getState().mobileNavOpen).toBe(false);
  });

  it("leaves Escape to a Modal open above the drawer, then closes on the next Escape", () => {
    mockViewport(false);
    const onModalClose = vi.fn();
    const { rerender } = renderWithQuery(
      <>
        <Sidebar />
      </>,
    );

    act(() => useUIStore.getState().setMobileNavOpen(true));
    expect(useUIStore.getState().mobileNavOpen).toBe(true);

    // Mount the Modal after the drawer is already open so its layer sits on top and its
    // document keydown listener is registered after the drawer's.
    rerender(
      <>
        <Sidebar />
        <Modal isOpen onClose={onModalClose} title="Üst pencere">
          içerik
        </Modal>
      </>,
    );
    expect(screen.getByRole("dialog", { name: "Üst pencere" })).toBeInTheDocument();

    fireEvent.keyDown(document, { key: "Escape" });
    expect(onModalClose).toHaveBeenCalledOnce();
    expect(useUIStore.getState().mobileNavOpen).toBe(true);

    rerender(
      <>
        <Sidebar />
      </>,
    );

    fireEvent.keyDown(document, { key: "Escape" });
    expect(useUIStore.getState().mobileNavOpen).toBe(false);
  });

  it("stays a focusable rail with the width toggle on desktop", () => {
    mockViewport(true);
    const { container } = renderWithQuery(<Sidebar />);
    expect(container.querySelector("aside")).not.toHaveAttribute("inert");
    expect(screen.getByRole("button", { name: "Daralt" })).toBeInTheDocument();
    expect(screen.queryByRole("button", { name: "Menüyü kapat" })).not.toBeInTheDocument();
  });

  it("prefixes project links with the active project path while keeping account and workspace settings global", () => {
    mockViewport(true);
    mockPath = "/w/acme/p/api/logs";
    setLastUsedProject({ workspaceSlug: "acme", projectSlug: "api" });

    renderWithQuery(<Sidebar />);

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
    const { unmount } = renderWithQuery(<Sidebar />);
    expect(screen.queryByRole("link", { name: "Platform" })).not.toBeInTheDocument();
    unmount();

    signInAs("ADMIN", "alice");
    renderWithQuery(<Sidebar />);
    expect(screen.getByRole("link", { name: "Platform" })).toHaveAttribute("href", "/platform");
  });

  it("marks the page the user is on, outside a project too", () => {
    mockViewport(true);
    mockPath = "/w/acme/settings/projects";

    renderWithQuery(<Sidebar />);

    expect(screen.getByRole("link", { name: "Çalışma alanı ayarları" })).toHaveAttribute(
      "aria-current",
      "page",
    );
    expect(screen.getByRole("link", { name: "Hesabım" })).not.toHaveAttribute("aria-current");
  });

  describe("role badge", () => {
    it("names a workspace owner by the workspace role, not the raw ADMIN enum", async () => {
      mockViewport(true);
      mockPath = "/w/acme/settings";
      signInAs("ADMIN", "alice");

      renderWithQuery(<Sidebar />);

      expect(await screen.findByText("Sahip")).toBeInTheDocument();
      expect(screen.queryByText("ADMIN")).not.toBeInTheDocument();
    });

    it("translates the project role for everyone else", async () => {
      mockViewport(true);
      mockPath = "/w/beta/settings";
      signInAs("VIEWER", "vera");

      renderWithQuery(<Sidebar />);

      expect(await screen.findByText("İzleyici")).toBeInTheDocument();
      expect(screen.queryByText("VIEWER")).not.toBeInTheDocument();
    });
  });
});
