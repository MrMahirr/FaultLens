import { QueryClientProvider, useQuery } from "@tanstack/react-query";
import userEvent from "@testing-library/user-event";
import { http, HttpResponse } from "msw";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { render, screen, waitFor, within } from "@/test/rtl";
import { API, ok, server } from "@/test/msw/server";
import { createTestQueryClient, renderWithQuery, signInAs } from "@/test/utils";
import toast from "react-hot-toast";
import { Sidebar } from "@/shared/components/layout/Sidebar";
import { useWorkspacesQuery } from "../api/useWorkspacesQuery";
import {
  apiClient,
  getActiveProjectId,
  PROJECT_HEADER,
  setActiveProjectId,
} from "@/shared/api/client";
import { QueryProvider } from "@/shared/components/providers/QueryProvider";
import { useCan, useRole } from "@/features/auth/hooks/useCan";
import { ProjectProvider, useWorkspacesListContext } from "./ProjectProvider";
import { useProject, useProjectPath } from "../hooks/useProject";
import { clearLastUsedProject, setLastUsedProject } from "../hooks/lastProject";
import { LegacyProjectRedirect } from "../components/LegacyProjectRedirect";
import { ProjectSwitcher } from "../components/ProjectSwitcher";

const replace = vi.fn();
const push = vi.fn();
let currentPathname = "/logs/12";
let currentSearch = "";

vi.mock("next/navigation", () => ({
  useRouter: () => ({ replace, push }),
  usePathname: () => currentPathname,
  useSearchParams: () => new URLSearchParams(currentSearch),
}));

const WORKSPACES_WIRE = [
  {
    id: 10,
    slug: "acme",
    name: "Acme Corp",
    type: "COMPANY",
    role: "OWNER",
    allow_host_sources: true,
    projects: [
      { id: 101, slug: "api", name: "API Service", role: "ADMIN" },
      { id: 102, slug: "web", name: "Web App", role: "EDITOR" },
    ],
  },
  {
    id: 20,
    slug: "beta",
    name: "Beta Labs",
    type: "PERSONAL",
    role: "MEMBER",
    allow_host_sources: false,
    projects: [{ id: 201, slug: "mobile", name: "Mobile App", role: "VIEWER" }],
  },
];

function registerWorkspaces(workspaces = WORKSPACES_WIRE) {
  server.use(http.get(`${API}/workspaces`, () => HttpResponse.json(ok(workspaces))));
}

function ProjectProbe() {
  const { workspace, project, role } = useProject();
  const projectPath = useProjectPath();
  const canEdit = useCan("edit");
  const canDelete = useCan("delete");
  const effectiveRole = useRole();

  const { data, isLoading } = useQuery({
    queryKey: ["sources"],
    queryFn: async () =>
      (await apiClient.get<{ data: Array<{ id: number; name: string }> }>(`${API}/sources`)).data
        .data,
  });

  return (
    <div>
      <p data-testid="context">
        {workspace.slug}/{project.slug}:{role}:{effectiveRole}
      </p>
      <p data-testid="path">{projectPath("/logs/12")}</p>
      <p data-testid="perms">
        edit={String(canEdit)} delete={String(canDelete)}
      </p>
      {isLoading ? (
        <p data-testid="sources-loading">loading-sources</p>
      ) : (
        <ul data-testid="sources-list">
          {(data ?? []).map((s) => (
            <li key={s.id}>{s.name}</li>
          ))}
        </ul>
      )}
    </div>
  );
}

describe("ProjectProvider", () => {
  beforeEach(() => {
    replace.mockReset();
    push.mockReset();
    currentPathname = "/logs/12";
    currentSearch = "";
    setActiveProjectId(null);
    clearLastUsedProject();
    sessionStorage.clear();
    localStorage.clear();
    signInAs("ADMIN", "alice");
  });

  afterEach(() => {
    setActiveProjectId(null);
    clearLastUsedProject();
  });

  it("provides workspace/project/role, projectPath, and rebuilds QueryClient cleanly on project change", async () => {
    registerWorkspaces();
    const seenHeaders: Array<string | null> = [];
    let resolveProjectB: (() => void) | null = null;

    server.use(
      http.get(`${API}/sources`, async ({ request }) => {
        const header = request.headers.get(PROJECT_HEADER);
        seenHeaders.push(header);
        if (header === "101") {
          return HttpResponse.json(ok([{ id: 1, name: "alpha-only-source" }]));
        }
        if (header === "201") {
          await new Promise<void>((resolve) => {
            resolveProjectB = resolve;
          });
          return HttpResponse.json(ok([{ id: 2, name: "beta-only-source" }]));
        }
        return HttpResponse.json(ok([]));
      }),
    );

    const { rerender } = render(
      <QueryProvider>
        <ProjectProvider workspaceSlug="acme" projectSlug="api">
          <ProjectProbe />
        </ProjectProvider>
      </QueryProvider>,
    );

    expect(await screen.findByText("alpha-only-source")).toBeInTheDocument();
    expect(screen.getByTestId("context")).toHaveTextContent("acme/api:ADMIN:ADMIN");
    expect(screen.getByTestId("path")).toHaveTextContent("/w/acme/p/api/logs/12");
    expect(seenHeaders).toEqual(["101"]);

    // Switch to project B (201) while its request is still in-flight:
    // old data from project A MUST disappear immediately and never be shown.
    rerender(
      <QueryProvider>
        <ProjectProvider workspaceSlug="beta" projectSlug="mobile">
          <ProjectProbe />
        </ProjectProvider>
      </QueryProvider>,
    );

    expect(screen.queryByText("alpha-only-source")).not.toBeInTheDocument();
    expect(screen.getByTestId("sources-loading")).toBeInTheDocument();
    expect(screen.getByTestId("context")).toHaveTextContent("beta/mobile:VIEWER:VIEWER");
    expect(screen.getByTestId("path")).toHaveTextContent("/w/beta/p/mobile/logs/12");

    await waitFor(() => expect(resolveProjectB).not.toBeNull());
    resolveProjectB!();

    expect(await screen.findByText("beta-only-source")).toBeInTheDocument();
    expect(screen.queryByText("alpha-only-source")).not.toBeInTheDocument();
    expect(seenHeaders).toEqual(["101", "201"]);
    // Only the persisted auth store and the per-user "recently used" list may exist in
    // localStorage; the project selection itself stays in per-tab memory/sessionStorage.
    expect(
      Object.keys(localStorage).filter(
        (k) => k !== "faultlens-auth" && !k.startsWith("faultlens:recent-projects:"),
      ),
    ).toEqual([]);
  });

  it("derives useCan strictly from the project membership role rather than the token role", async () => {
    registerWorkspaces();
    server.use(http.get(`${API}/sources`, () => HttpResponse.json(ok([]))));

    // Token says global ADMIN, but project membership in beta/mobile is VIEWER.
    signInAs("ADMIN", "alice");
    const { rerender } = render(
      <QueryProvider>
        <ProjectProvider workspaceSlug="beta" projectSlug="mobile">
          <ProjectProbe />
        </ProjectProvider>
      </QueryProvider>,
    );

    expect(await screen.findByTestId("perms")).toHaveTextContent("edit=false delete=false");

    // Token says global VIEWER, but project membership in acme/api is ADMIN.
    signInAs("VIEWER", "alice");
    rerender(
      <QueryProvider>
        <ProjectProvider workspaceSlug="acme" projectSlug="api">
          <ProjectProbe />
        </ProjectProvider>
      </QueryProvider>,
    );

    expect(await screen.findByTestId("perms")).toHaveTextContent("edit=true delete=true");

    // Token says global VIEWER, project membership in acme/web is EDITOR.
    rerender(
      <QueryProvider>
        <ProjectProvider workspaceSlug="acme" projectSlug="web">
          <ProjectProbe />
        </ProjectProvider>
      </QueryProvider>,
    );

    expect(await screen.findByTestId("perms")).toHaveTextContent("edit=true delete=false");
  });

  it("shows the same not-found / no-access screen for unknown workspaces and inaccessible projects", async () => {
    registerWorkspaces();

    const { rerender } = render(
      <QueryProvider>
        <ProjectProvider workspaceSlug="does-not-exist" projectSlug="secret">
          <ProjectProbe />
        </ProjectProvider>
      </QueryProvider>,
    );

    expect(
      await screen.findByRole("heading", { name: "Bulunamadı veya erişiminiz yok" }),
    ).toBeInTheDocument();
    expect(getActiveProjectId()).toBeNull();
    expect(screen.getByRole("link", { name: /Erişilebilir projeye git/ })).toHaveAttribute(
      "href",
      "/w/acme/p/api/dashboard",
    );

    // Known workspace, inaccessible / unknown project: identical screen (no existence leak).
    rerender(
      <QueryProvider>
        <ProjectProvider workspaceSlug="acme" projectSlug="other-team-project">
          <ProjectProbe />
        </ProjectProvider>
      </QueryProvider>,
    );

    expect(
      await screen.findByRole("heading", { name: "Bulunamadı veya erişiminiz yok" }),
    ).toBeInTheDocument();
    expect(getActiveProjectId()).toBeNull();
  });
});

describe("ProjectProvider (races and failures)", () => {
  beforeEach(() => {
    setActiveProjectId(null);
    clearLastUsedProject();
    sessionStorage.clear();
    signInAs("ADMIN", "alice");
  });

  afterEach(() => {
    setActiveProjectId(null);
    vi.restoreAllMocks();
  });

  it("never shows project A's late response after the user switched to project B", async () => {
    registerWorkspaces();
    // Set only when A's request reaches the server: the test must wait for that, not pass early.
    const late: { releaseA?: () => void } = {};
    server.use(
      http.get(`${API}/sources`, async ({ request }) => {
        if (request.headers.get(PROJECT_HEADER) === "101") {
          await new Promise<void>((resolve) => {
            late.releaseA = resolve;
          });
          return HttpResponse.json(ok([{ id: 1, name: "alpha-late-source" }]));
        }
        return HttpResponse.json(ok([{ id: 2, name: "beta-source" }]));
      }),
    );
    const tree = (workspace: string, project: string) => (
      <QueryProvider>
        <ProjectProvider workspaceSlug={workspace} projectSlug={project}>
          <ProjectProbe />
        </ProjectProvider>
      </QueryProvider>
    );

    const { rerender } = render(tree("acme", "api"));
    expect(await screen.findByTestId("sources-loading")).toBeInTheDocument();
    await waitFor(() => expect(late.releaseA).toBeDefined());

    rerender(tree("beta", "mobile"));
    expect(await screen.findByText("beta-source")).toBeInTheDocument();

    late.releaseA?.(); // A answers only now, long after B is on screen
    await new Promise((resolve) => setTimeout(resolve, 50));

    expect(screen.queryByText("alpha-late-source")).not.toBeInTheDocument();
    expect(screen.getByText("beta-source")).toBeInTheDocument();
    expect(screen.getByTestId("context")).toHaveTextContent("beta/mobile");
  });

  it("keeps the project on screen when a background refresh of the workspace list fails", async () => {
    registerWorkspaces();
    server.use(http.get(`${API}/sources`, () => HttpResponse.json(ok([]))));
    const user = userEvent.setup();

    function RefreshButton() {
      const list = useWorkspacesListContext();
      return <button onClick={() => list?.refetch()}>refresh</button>;
    }

    render(
      <QueryClientProvider client={createTestQueryClient()}>
        <ProjectProvider workspaceSlug="acme" projectSlug="api">
          <ProjectProbe />
          <RefreshButton />
        </ProjectProvider>
      </QueryClientProvider>,
    );
    expect(await screen.findByTestId("context")).toHaveTextContent("acme/api:ADMIN:ADMIN");

    let refreshed = false;
    server.use(
      http.get(`${API}/workspaces`, () => {
        refreshed = true;
        return HttpResponse.json({ success: false }, { status: 500 });
      }),
    );
    await user.click(screen.getByRole("button", { name: "refresh" }));
    await waitFor(() => expect(refreshed).toBe(true));
    await new Promise((resolve) => setTimeout(resolve, 50));

    expect(screen.getByTestId("context")).toHaveTextContent("acme/api:ADMIN:ADMIN");
    expect(screen.queryByText("Çalışma alanları yüklenemedi")).not.toBeInTheDocument();
  });

  it("shows the load error when the workspace list was never loaded", async () => {
    server.use(
      http.get(`${API}/workspaces`, () => HttpResponse.json({ success: false }, { status: 500 })),
    );

    render(
      <QueryClientProvider client={createTestQueryClient()}>
        <ProjectProvider workspaceSlug="acme" projectSlug="api">
          <ProjectProbe />
        </ProjectProvider>
      </QueryClientProvider>,
    );

    expect(await screen.findByText("Çalışma alanları yüklenemedi")).toBeInTheDocument();
  });

  it("shows the not-found screen for an address with a stray percent sign", async () => {
    registerWorkspaces();

    render(
      <QueryProvider>
        <ProjectProvider workspaceSlug="acme%" projectSlug="%zz">
          <ProjectProbe />
        </ProjectProvider>
      </QueryProvider>,
    );

    expect(
      await screen.findByRole("heading", { name: "Bulunamadı veya erişiminiz yok" }),
    ).toBeInTheDocument();
  });

  it("dismisses the toasts of the project the user leaves", async () => {
    registerWorkspaces();
    server.use(http.get(`${API}/sources`, () => HttpResponse.json(ok([]))));
    const dismiss = vi.spyOn(toast, "dismiss");
    const tree = (workspace: string, project: string) => (
      <QueryProvider>
        <ProjectProvider workspaceSlug={workspace} projectSlug={project}>
          <ProjectProbe />
        </ProjectProvider>
      </QueryProvider>
    );

    const { rerender } = render(tree("acme", "api"));
    await screen.findByTestId("context");
    dismiss.mockClear();

    rerender(tree("beta", "mobile"));

    await waitFor(() => expect(dismiss).toHaveBeenCalled());
  });

  it("keeps the workspace list of one user from being served to the next user of the tab", async () => {
    let requests = 0;
    server.use(
      http.get(`${API}/workspaces`, () => {
        requests += 1;
        return HttpResponse.json(ok(requests === 1 ? WORKSPACES_WIRE : [WORKSPACES_WIRE[1]]));
      }),
    );
    function Names() {
      const { data } = useWorkspacesQuery();
      return <p data-testid="names">{(data ?? []).map((w) => w.slug).join(",")}</p>;
    }
    const client = createTestQueryClient();
    const tree = (
      <QueryClientProvider client={client}>
        <Names />
      </QueryClientProvider>
    );

    signInAs("ADMIN", "alice");
    const { rerender } = render(tree);
    await waitFor(() => expect(screen.getByTestId("names")).toHaveTextContent("acme,beta"));

    signInAs("ADMIN", "bob");
    rerender(tree);

    await waitFor(() => expect(screen.getByTestId("names")).toHaveTextContent(/^beta$/));
    expect(requests).toBe(2);
  });
});

describe("Sidebar API keys entry", () => {
  beforeEach(() => {
    window.matchMedia = vi.fn().mockImplementation((query: string) => ({
      matches: query.includes("min-width: 1024px"),
      media: query,
      addEventListener: vi.fn(),
      removeEventListener: vi.fn(),
    }));
    currentPathname = "/w/acme/p/api/logs";
    signInAs("ADMIN", "alice");
    registerWorkspaces();
    server.use(http.get(`${API}/sources`, () => HttpResponse.json(ok([]))));
  });

  const renderSidebar = (workspace: string, project: string) =>
    render(
      <QueryProvider>
        <ProjectProvider workspaceSlug={workspace} projectSlug={project}>
          <Sidebar />
        </ProjectProvider>
      </QueryProvider>,
    );

  it("is offered to project admins and links to the project's page", async () => {
    renderSidebar("acme", "api");

    expect(await screen.findByRole("link", { name: "API anahtarları" })).toHaveAttribute(
      "href",
      "/w/acme/p/api/api-keys",
    );
  });

  it("is hidden from editors and viewers of the project, whatever their token role", async () => {
    renderSidebar("acme", "web"); // EDITOR here, while the token says ADMIN

    expect(await screen.findByRole("link", { name: "Kaynaklar" })).toBeInTheDocument();
    expect(screen.queryByRole("link", { name: "API anahtarları" })).not.toBeInTheDocument();
  });
});

describe("LegacyProjectRedirect", () => {
  beforeEach(() => {
    replace.mockReset();
    clearLastUsedProject();
    sessionStorage.clear();
    signInAs("ADMIN", "alice");
  });

  it("redirects old addresses to the first accessible project when no last-used project is stored", async () => {
    registerWorkspaces();
    currentPathname = "/logs/12";
    currentSearch = "tab=context";

    renderWithQuery(<LegacyProjectRedirect />);

    await waitFor(() => expect(replace).toHaveBeenCalledWith("/w/acme/p/api/logs/12?tab=context"));
  });

  it("prefers the tab's last used project from sessionStorage when still accessible", async () => {
    registerWorkspaces();
    setLastUsedProject({ workspaceSlug: "beta", projectSlug: "mobile" });
    currentPathname = "/sources";
    currentSearch = "";

    renderWithQuery(<LegacyProjectRedirect />);

    await waitFor(() => expect(replace).toHaveBeenCalledWith("/w/beta/p/mobile/sources"));
  });

  it("falls back to the first accessible project if the stored last-used project is no longer accessible", async () => {
    registerWorkspaces();
    setLastUsedProject({ workspaceSlug: "revoked", projectSlug: "old" });
    currentPathname = "/dashboard";

    renderWithQuery(<LegacyProjectRedirect />);

    await waitFor(() => expect(replace).toHaveBeenCalledWith("/w/acme/p/api/dashboard"));
  });

  it("sends a moved page (settings tab) to its project address, without the old query", async () => {
    registerWorkspaces();
    setLastUsedProject({ workspaceSlug: "beta", projectSlug: "mobile" });
    currentPathname = "/settings";
    currentSearch = "tab=apiKeys";

    renderWithQuery(<LegacyProjectRedirect to="/api-keys" />);

    await waitFor(() => expect(replace).toHaveBeenCalledWith("/w/beta/p/mobile/api-keys"));
  });

  it("shows an empty state when the user has no accessible projects", async () => {
    registerWorkspaces([{ ...WORKSPACES_WIRE[0], projects: [] }]);
    currentPathname = "/dashboard";

    renderWithQuery(<LegacyProjectRedirect />);

    expect(
      await screen.findByRole("heading", { name: "Erişilebilir proje yok" }),
    ).toBeInTheDocument();
    expect(replace).not.toHaveBeenCalled();
  });
});

describe("ProjectSwitcher", () => {
  beforeEach(() => {
    push.mockReset();
    currentPathname = "/w/acme/p/api/logs/12";
    signInAs("ADMIN", "alice");
  });

  it("lists projects grouped by workspace and navigates to the chosen project's section", async () => {
    registerWorkspaces();
    server.use(http.get(`${API}/sources`, () => HttpResponse.json(ok([]))));
    const user = userEvent.setup();

    render(
      <QueryProvider>
        <ProjectProvider workspaceSlug="acme" projectSlug="api">
          <ProjectSwitcher />
        </ProjectProvider>
      </QueryProvider>,
    );

    const trigger = await screen.findByRole("button", { name: /^Proje:/ });
    expect(trigger).toHaveTextContent("API Service");

    await user.click(trigger);

    const list = screen.getByRole("listbox", { name: "Proje değiştir" });
    expect(within(list).getByText("Acme Corp")).toBeInTheDocument();
    expect(within(list).getByText("Beta Labs")).toBeInTheDocument();
    const mobileOption = within(list).getByRole("option", { name: /Mobile App/ });
    await user.click(mobileOption);

    // Detail path /logs/12 normalizes to /logs in the destination project.
    expect(push).toHaveBeenCalledWith("/w/beta/p/mobile/logs");
  });
});
