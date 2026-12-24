import { http, HttpResponse } from "msw";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { screen, waitFor } from "@/test/rtl";
import { API, ok, server } from "@/test/msw/server";
import { renderWithQuery, signInAs } from "@/test/utils";
import { clearLastUsedProject, setLastUsedProject } from "@/features/workspaces/hooks/lastProject";
import SettingsPage from "./page";

const replace = vi.fn();
let search = "";

vi.mock("next/navigation", () => ({
  useRouter: () => ({ replace, push: vi.fn() }),
  usePathname: () => "/settings",
  useSearchParams: () => new URLSearchParams(search),
}));

function registerWorkspaces(projects: Array<{ id: number; slug: string; role: string }>) {
  server.use(
    http.get(`${API}/workspaces`, () =>
      HttpResponse.json(
        ok([
          {
            id: 10,
            slug: "acme",
            name: "Acme",
            type: "COMPANY",
            role: "OWNER",
            projects: projects.map((project) => ({ ...project, name: project.slug })),
          },
        ]),
      ),
    ),
  );
}

describe("SettingsPage (old address)", () => {
  beforeEach(() => {
    replace.mockReset();
    clearLastUsedProject();
    signInAs("ADMIN", "alice");
    registerWorkspaces([{ id: 101, slug: "api", role: "ADMIN" }]);
  });

  it.each([
    ["", "/account"],
    ["tab=appearance", "/account?tab=appearance"],
    ["tab=account", "/account?tab=account"],
    ["tab=notifications", "/account?tab=notifications"],
    ["tab=nonsense", "/account"],
  ])("sends ?%s to %s", async (query, destination) => {
    search = query;
    renderWithQuery(<SettingsPage />);

    await waitFor(() => expect(replace).toHaveBeenCalledWith(destination));
  });

  it("sends the installation tabs to /platform for a platform administrator", async () => {
    search = "tab=users";
    renderWithQuery(<SettingsPage />);

    await waitFor(() => expect(replace).toHaveBeenCalledWith("/platform?tab=users"));
  });

  it("does not send anyone else to a page that would refuse them", async () => {
    signInAs("EDITOR", "erin");
    search = "tab=system";
    renderWithQuery(<SettingsPage />);

    await waitFor(() => expect(replace).toHaveBeenCalledWith("/account"));
  });

  it("sends an old ?tab=apiKeys link to the project's API keys page", async () => {
    search = "tab=apiKeys";
    setLastUsedProject({ workspaceSlug: "acme", projectSlug: "api" });

    renderWithQuery(<SettingsPage />);

    await waitFor(() => expect(replace).toHaveBeenCalledWith("/w/acme/p/api/api-keys"));
  });

  it("opens the API keys in a project where the user is ADMIN, not in the last used viewer one", async () => {
    registerWorkspaces([
      { id: 101, slug: "api", role: "VIEWER" },
      { id: 102, slug: "web", role: "ADMIN" },
    ]);
    search = "tab=apiKeys";
    setLastUsedProject({ workspaceSlug: "acme", projectSlug: "api" });

    renderWithQuery(<SettingsPage />);

    await waitFor(() => expect(replace).toHaveBeenCalledWith("/w/acme/p/web/api-keys"));
    expect(screen.queryByRole("heading")).not.toBeInTheDocument();
  });
});
