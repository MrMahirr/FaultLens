import { http, HttpResponse } from "msw";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { screen, waitFor } from "@/test/rtl";
import { API, ok, server } from "@/test/msw/server";
import { renderWithQuery, signInAs } from "@/test/utils";
import { clearLastUsedProject } from "../hooks/lastProject";
import { WorkspaceSettingsProvider } from "../providers/WorkspaceSettingsProvider";
import { WorkspaceHome } from "./WorkspaceHome";

const replace = vi.fn();
vi.mock("next/navigation", () => ({
  useRouter: () => ({ push: vi.fn(), replace }),
  usePathname: () => "/w/acme",
  useSearchParams: () => new URLSearchParams(),
}));

function serve(role: string, projects: unknown[]) {
  server.use(
    http.get(`${API}/workspaces`, () =>
      HttpResponse.json(
        ok([{ id: 10, slug: "acme", name: "Acme Corp", type: "COMPANY", role, projects }]),
      ),
    ),
  );
}

function renderHome() {
  return renderWithQuery(
    <WorkspaceSettingsProvider workspaceSlug="acme">
      <WorkspaceHome />
    </WorkspaceSettingsProvider>,
  );
}

describe("WorkspaceHome", () => {
  beforeEach(() => {
    replace.mockReset();
    clearLastUsedProject();
    signInAs("VIEWER", "bora");
  });

  it("opens the first project of the workspace", async () => {
    serve("MEMBER", [{ id: 101, slug: "api", name: "API", role: "VIEWER" }]);
    renderHome();
    await waitFor(() => expect(replace).toHaveBeenCalledWith("/w/acme/p/api/dashboard"));
  });

  it("tells a member without a project to ask an administrator, with no error and no redirect", async () => {
    serve("MEMBER", []);
    renderHome();

    expect(
      await screen.findByRole("heading", { name: "Henüz bir projeye erişiminiz yok" }),
    ).toBeInTheDocument();
    expect(screen.getByText(/Bir yöneticiden proje erişimi isteyin/)).toBeInTheDocument();
    expect(screen.queryByRole("alert")).not.toBeInTheDocument();
    expect(replace).not.toHaveBeenCalled();
  });

  it("sends a manager without a project to the project settings", async () => {
    serve("OWNER", []);
    renderHome();

    expect(await screen.findByText(/henüz proje yok/)).toBeInTheDocument();
    expect(screen.getByRole("link", { name: "Çalışma alanı ayarları" })).toHaveAttribute(
      "href",
      "/w/acme/settings/projects",
    );
  });
});
