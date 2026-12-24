import userEvent from "@testing-library/user-event";
import { http, HttpResponse } from "msw";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { MESSAGES } from "@/messages";
import { screen, waitFor, within } from "@/test/rtl";
import { API, ok, server } from "@/test/msw/server";
import { renderWithQuery, signInAs } from "@/test/utils";
import { ProjectsPanel } from "./ProjectsPanel";
import type { Workspace } from "../types/workspace.types";

vi.mock("next/navigation", () => ({
  useRouter: () => ({ push: vi.fn(), replace: vi.fn() }),
  usePathname: () => "/w/acme/settings/projects",
  useSearchParams: () => new URLSearchParams(),
}));

function workspaceWith(
  role: Workspace["role"],
  projects: Workspace["projects"] = [
    { id: 101, slug: "api", name: "API Service", role: "ADMIN" },
    { id: 102, slug: "web", name: "Web App", role: "EDITOR" },
  ],
): Workspace {
  return {
    id: 10,
    slug: "acme",
    name: "Acme",
    type: "COMPANY",
    role,
    managed: false,
    allowHostSources: true,
    projects,
  };
}

describe("ProjectsPanel", () => {
  beforeEach(() => {
    signInAs("ADMIN", "alice");
    server.use(http.get(`${API}/workspaces`, () => HttpResponse.json(ok([]))));
  });

  it("lists the projects with their address and links each to its dashboard", () => {
    renderWithQuery(<ProjectsPanel workspace={workspaceWith("OWNER")} />);

    expect(screen.getByText("API Service")).toBeInTheDocument();
    expect(screen.getByText("web")).toBeInTheDocument();
    expect(screen.getByRole("link", { name: "API Service projesini aç" })).toHaveAttribute(
      "href",
      "/w/acme/p/api/dashboard",
    );
  });

  it("lets owners and admins create, edit and delete", () => {
    renderWithQuery(<ProjectsPanel workspace={workspaceWith("ADMIN")} />);

    expect(screen.getByRole("button", { name: "Yeni proje" })).toBeInTheDocument();
    expect(screen.getByRole("button", { name: "Web App projesini düzenle" })).toBeInTheDocument();
    expect(screen.getByRole("button", { name: "Web App projesini sil" })).toBeInTheDocument();
  });

  it("only shows the list to a plain member", () => {
    renderWithQuery(<ProjectsPanel workspace={workspaceWith("MEMBER")} />);

    expect(screen.getByText(/Projeleri yalnızca çalışma alanı sahipleri/)).toBeInTheDocument();
    expect(screen.queryByRole("button", { name: "Yeni proje" })).not.toBeInTheDocument();
    expect(screen.queryByRole("button", { name: /projesini sil/ })).not.toBeInTheDocument();
    expect(screen.queryByRole("button", { name: /projesini düzenle/ })).not.toBeInTheDocument();
  });

  it("switches delete off for the last project and says why", async () => {
    const user = userEvent.setup();
    renderWithQuery(
      <ProjectsPanel
        workspace={workspaceWith("OWNER", [{ id: 101, slug: "api", name: "API", role: "ADMIN" }])}
      />,
    );

    const remove = screen.getByRole("button", { name: "API projesini sil" });
    expect(remove).toHaveAttribute("aria-disabled", "true");
    expect(remove).toHaveAccessibleDescription("Çalışma alanının son projesi silinemez.");
    await user.click(remove);

    expect(screen.queryByRole("alertdialog")).not.toBeInTheDocument();
    expect(screen.getAllByText(/Çalışma alanının son projesi silinemez/).length).toBeGreaterThan(0);
  });

  it("disables delete for the default project (id 1) even when another project exists", async () => {
    const user = userEvent.setup();
    renderWithQuery(
      <ProjectsPanel
        workspace={workspaceWith("OWNER", [
          { id: 1, slug: "default", name: "Default", role: "ADMIN" },
          { id: 102, slug: "web", name: "Web App", role: "ADMIN" },
        ])}
      />,
    );

    const defaultRemove = screen.getByRole("button", { name: "Default projesini sil" });
    expect(defaultRemove).toHaveAttribute("aria-disabled", "true");
    expect(defaultRemove).toHaveAccessibleDescription("Kurulumun varsayılan projesi silinemez.");
    await user.click(defaultRemove);
    expect(screen.queryByRole("alertdialog")).not.toBeInTheDocument();

    const otherRemove = screen.getByRole("button", { name: "Web App projesini sil" });
    expect(otherRemove).not.toHaveAttribute("aria-disabled");
  });

  it("deletes a project only after its name is typed", async () => {
    const deleted: string[] = [];
    server.use(
      http.delete(`${API}/projects/102`, ({ request }) => {
        deleted.push(new URL(request.url).searchParams.get("confirm_name") ?? "");
        return new HttpResponse(null, { status: 204 });
      }),
    );
    const user = userEvent.setup();
    renderWithQuery(<ProjectsPanel workspace={workspaceWith("OWNER")} />);

    await user.click(screen.getByRole("button", { name: "Web App projesini sil" }));
    const dialog = await screen.findByRole("alertdialog");
    expect(within(dialog).getByRole("button", { name: "Projeyi sil" })).toBeDisabled();
    await user.type(within(dialog).getByLabelText(/Onaylamak için/), "Web App");
    await user.click(within(dialog).getByRole("button", { name: "Projeyi sil" }));

    await waitFor(() => expect(deleted).toEqual(["Web App"]));
    await waitFor(() => expect(screen.queryByRole("alertdialog")).not.toBeInTheDocument());
  });

  it("renames a project and sends only what changed", async () => {
    const bodies: unknown[] = [];
    server.use(
      http.patch(`${API}/projects/102`, async ({ request }) => {
        bodies.push(await request.json());
        return HttpResponse.json(ok({ id: 102, slug: "web", name: "Website", role: "ADMIN" }));
      }),
    );
    const user = userEvent.setup();
    renderWithQuery(<ProjectsPanel workspace={workspaceWith("OWNER")} />);

    await user.click(screen.getByRole("button", { name: "Web App projesini düzenle" }));
    const dialog = await screen.findByRole("dialog", { name: "Projeyi düzenle" });
    const save = within(dialog).getByRole("button", { name: "Kaydet" });
    expect(save).toBeDisabled();
    const name = within(dialog).getByLabelText("Proje adı");
    await user.clear(name);
    await user.type(name, "Website");
    await user.click(save);

    await waitFor(() => expect(bodies).toEqual([{ name: "Website" }]));
  });

  it("warns that a new slug breaks the old links", async () => {
    const user = userEvent.setup();
    renderWithQuery(<ProjectsPanel workspace={workspaceWith("OWNER")} />);

    await user.click(screen.getByRole("button", { name: "Web App projesini düzenle" }));
    const dialog = await screen.findByRole("dialog", { name: "Projeyi düzenle" });
    expect(within(dialog).queryByText(/eski bağlantılar açılmaz/)).not.toBeInTheDocument();
    const slug = within(dialog).getByLabelText("Kısa ad (slug)");
    await user.clear(slug);
    await user.type(slug, "website");

    expect(within(dialog).getByText(/eski bağlantılar açılmaz/)).toBeInTheDocument();
  });

  it("renders the project-create help button beside the heading even for a plain member", () => {
    renderWithQuery(<ProjectsPanel workspace={workspaceWith("MEMBER")} />);

    const heading = screen.getByRole("heading", { level: 2, name: "Projeler" });
    const help = screen.getByRole("button", {
      name: `Yardım: ${MESSAGES.tr.help.topics["project-create"].title}`,
    });
    expect(heading).toHaveAccessibleName("Projeler");
    expect(heading).not.toContainElement(help);
    expect(heading.parentElement).toContainElement(help);
  });
});
