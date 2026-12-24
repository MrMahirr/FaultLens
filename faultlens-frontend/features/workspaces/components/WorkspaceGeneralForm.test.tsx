import userEvent from "@testing-library/user-event";
import { http, HttpResponse } from "msw";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { screen, waitFor } from "@/test/rtl";
import { API, ok, server } from "@/test/msw/server";
import { renderWithQuery, signInAs } from "@/test/utils";
import { WorkspaceGeneralForm } from "./WorkspaceGeneralForm";
import type { Workspace } from "../types/workspace.types";

const replace = vi.fn();
vi.mock("next/navigation", () => ({
  useRouter: () => ({ push: vi.fn(), replace }),
  usePathname: () => "/w/acme/settings",
  useSearchParams: () => new URLSearchParams(),
}));

const workspace = (role: Workspace["role"]): Workspace => ({
  id: 10,
  slug: "acme",
  name: "Acme Corp",
  type: "COMPANY",
  role,
  managed: false,
  allowHostSources: true,
  projects: [],
});

describe("WorkspaceGeneralForm", () => {
  beforeEach(() => {
    replace.mockReset();
    signInAs("ADMIN", "alice");
    server.use(http.get(`${API}/workspaces`, () => HttpResponse.json(ok([]))));
  });

  it("is read only for a member", () => {
    renderWithQuery(<WorkspaceGeneralForm workspace={workspace("MEMBER")} />);

    expect(screen.getByLabelText("Çalışma alanı adı")).toBeDisabled();
    expect(screen.getByLabelText("Kısa ad (slug)")).toBeDisabled();
    expect(screen.queryByRole("button", { name: "Değişiklikleri kaydet" })).not.toBeInTheDocument();
    expect(screen.getByText(/yalnızca sahipler ve yöneticiler/)).toBeInTheDocument();
  });

  it("saves only the changed name and stays on the page", async () => {
    const bodies: unknown[] = [];
    server.use(
      http.patch(`${API}/workspaces/10`, async ({ request }) => {
        bodies.push(await request.json());
        return HttpResponse.json(ok({ ...workspace("OWNER"), name: "Acme Labs", projects: [] }));
      }),
    );
    const user = userEvent.setup();
    renderWithQuery(<WorkspaceGeneralForm workspace={workspace("OWNER")} />);
    const save = screen.getByRole("button", { name: "Değişiklikleri kaydet" });
    expect(save).toBeDisabled();

    const name = screen.getByLabelText("Çalışma alanı adı");
    await user.clear(name);
    await user.type(name, "Acme Labs");
    await user.click(save);

    await waitFor(() => expect(bodies).toEqual([{ name: "Acme Labs" }]));
    expect(replace).not.toHaveBeenCalled();
  });

  it("follows the workspace to its new address when the slug changes", async () => {
    server.use(
      http.patch(`${API}/workspaces/10`, () =>
        HttpResponse.json(ok({ ...workspace("OWNER"), slug: "acme-labs" })),
      ),
    );
    const user = userEvent.setup();
    renderWithQuery(<WorkspaceGeneralForm workspace={workspace("OWNER")} />);

    const slug = screen.getByLabelText("Kısa ad (slug)");
    await user.clear(slug);
    await user.type(slug, "acme-labs");
    expect(screen.getByText(/eski bağlantılar açılmaz/)).toBeInTheDocument();
    await user.click(screen.getByRole("button", { name: "Değişiklikleri kaydet" }));

    await waitFor(() => expect(replace).toHaveBeenCalledWith("/w/acme-labs/settings"));
  });
});
