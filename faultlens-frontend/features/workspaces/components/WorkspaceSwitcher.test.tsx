import userEvent from "@testing-library/user-event";
import { http, HttpResponse } from "msw";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { render, screen } from "@/test/rtl";
import { API, ok, server } from "@/test/msw/server";
import { renderWithQuery, signInAs } from "@/test/utils";
import { QueryProvider } from "@/shared/components/providers/QueryProvider";
import { setActiveProjectId } from "@/shared/api/client";
import { ProjectProvider } from "../providers/ProjectProvider";
import { clearLastUsedProject, setLastUsedProject } from "../hooks/lastProject";
import { WorkspaceSwitcher } from "./WorkspaceSwitcher";
import { WORKSPACES_WIRE } from "./workspaceFixtures";

const push = vi.fn();
let pathname = "/w/acme/p/api/logs";
vi.mock("next/navigation", () => ({
  useRouter: () => ({ push, replace: vi.fn() }),
  usePathname: () => pathname,
  useSearchParams: () => new URLSearchParams(),
}));

describe("WorkspaceSwitcher", () => {
  beforeEach(() => {
    push.mockReset();
    setActiveProjectId(null);
    clearLastUsedProject();
    pathname = "/w/acme/p/api/logs";
    signInAs("ADMIN", "alice");
    server.use(
      http.get(`${API}/workspaces`, () => HttpResponse.json(ok(WORKSPACES_WIRE))),
      http.get(`${API}/alarms/stats`, () => HttpResponse.json(ok({}))),
    );
  });

  function renderInProject() {
    return render(
      <QueryProvider>
        <ProjectProvider workspaceSlug="acme" projectSlug="api">
          <WorkspaceSwitcher />
        </ProjectProvider>
      </QueryProvider>,
    );
  }

  it("shows the current workspace and lists all of them with the user's role", async () => {
    const user = userEvent.setup();
    renderInProject();

    const trigger = await screen.findByRole("button", { name: /^Çalışma alanı:/ });
    expect(trigger).toHaveTextContent("Acme Corp");
    await user.click(trigger);

    const [acme, beta] = screen.getAllByRole("option");
    expect(acme).toHaveTextContent("Acme Corp");
    expect(acme).toHaveTextContent("Sahip");
    expect(acme).toHaveAttribute("aria-selected", "true");
    expect(beta).toHaveTextContent("Beta Labs");
    expect(beta).toHaveTextContent("Üye");
  });

  it("opens the project last used in the chosen workspace, else its first one", async () => {
    const user = userEvent.setup();
    renderInProject();
    const trigger = await screen.findByRole("button", { name: /^Çalışma alanı:/ });

    trigger.focus();
    await user.keyboard("{ArrowDown}{ArrowDown}{Enter}");

    expect(push).toHaveBeenCalledWith("/w/beta/p/mobile/dashboard");
  });

  it("stays on the settings when switching from a workspace settings page", async () => {
    pathname = "/w/acme/settings/projects";
    setLastUsedProject({ workspaceSlug: "acme", projectSlug: "api" });
    const user = userEvent.setup();
    renderWithQuery(<WorkspaceSwitcher />);
    const trigger = await screen.findByRole("button", { name: /^Çalışma alanı:/ });

    await user.click(trigger);
    await user.click(screen.getByRole("option", { name: /Beta Labs/ }));

    expect(push).toHaveBeenCalledWith("/w/beta/settings");
  });

  it("does nothing when the current workspace is chosen again", async () => {
    const user = userEvent.setup();
    renderInProject();

    await user.click(await screen.findByRole("button", { name: /^Çalışma alanı:/ }));
    await user.click(screen.getByRole("option", { name: /Acme Corp/ }));

    expect(push).not.toHaveBeenCalled();
  });

  it("opens the create-workspace form from the footer", async () => {
    const user = userEvent.setup();
    renderInProject();

    await user.click(await screen.findByRole("button", { name: /^Çalışma alanı:/ }));
    await user.click(screen.getByRole("button", { name: "Çalışma alanı oluştur" }));

    expect(
      await screen.findByRole("dialog", { name: "Çalışma alanı oluştur" }),
    ).toBeInTheDocument();
  });

  it("does not offer to create a workspace to anyone but platform administrators", async () => {
    signInAs("EDITOR", "alice");
    const user = userEvent.setup();
    renderInProject();

    await user.click(await screen.findByRole("button", { name: /^Çalışma alanı:/ }));

    expect(screen.getAllByRole("option")).toHaveLength(2);
    expect(screen.queryByRole("button", { name: "Çalışma alanı oluştur" })).not.toBeInTheDocument();
  });

  it("stays reachable on narrow screens: the name lives in the accessible name, not only in text", async () => {
    renderInProject();

    const trigger = await screen.findByRole("button", { name: /^Çalışma alanı:/ });

    expect(trigger).toHaveAccessibleName("Çalışma alanı: Acme Corp");
    expect(trigger.parentElement?.className ?? "").not.toMatch(/\bhidden\b/);
  });

  it("opens the workspace's own page when the member has no project there yet", async () => {
    server.use(
      http.get(`${API}/workspaces`, () =>
        HttpResponse.json(
          ok([
            ...WORKSPACES_WIRE,
            { id: 30, slug: "gamma", name: "Gamma", type: "COMPANY", role: "MEMBER", projects: [] },
          ]),
        ),
      ),
    );
    const user = userEvent.setup();
    renderInProject();

    await user.click(await screen.findByRole("button", { name: /^Çalışma alanı:/ }));
    await user.click(screen.getByRole("option", { name: /Gamma/ }));

    expect(push).toHaveBeenCalledWith("/w/gamma");
  });
});
