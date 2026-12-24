import { http, HttpResponse } from "msw";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { render, screen, waitFor } from "@/test/rtl";
import { API, ok, server } from "@/test/msw/server";
import { workspace } from "../testing/fixtures";
import { ManagersOnly } from "./ManagersOnly";
import { MembersAwareSettingsView } from "./MembersAwareSettingsView";
import { WorkspaceSettingsProvider } from "@/features/workspaces/providers/WorkspaceSettingsProvider";
import { renderWithQuery } from "@/test/utils";
import { signInAccount } from "../testing/fixtures";

const replace = vi.fn();
vi.mock("next/navigation", () => ({
  useRouter: () => ({ push: vi.fn(), replace }),
  usePathname: () => "/w/acme/settings/members",
  useSearchParams: () => new URLSearchParams(),
}));

describe("ManagersOnly", () => {
  beforeEach(() => replace.mockReset());

  it("shows owners and admins the page", () => {
    render(<ManagersOnly workspace={workspace({ role: "ADMIN" })}>members page</ManagersOnly>);
    expect(screen.getByText("members page")).toBeInTheDocument();
    expect(replace).not.toHaveBeenCalled();
  });

  it("sends a plain member to the general settings, without rendering the page or an error", async () => {
    render(<ManagersOnly workspace={workspace({ role: "MEMBER" })}>members page</ManagersOnly>);

    expect(screen.queryByText("members page")).not.toBeInTheDocument();
    expect(screen.queryByRole("alert")).not.toBeInTheDocument();
    await waitFor(() => expect(replace).toHaveBeenCalledWith("/w/acme/settings"));
  });
});

describe("settings tabs", () => {
  beforeEach(() => signInAccount(1, "alice"));

  function serveWorkspace(role: string) {
    const calls = { members: 0, invitations: 0 };
    server.use(
      http.get(`${API}/workspaces`, () =>
        HttpResponse.json(
          ok([{ id: 10, slug: "acme", name: "Acme Corp", type: "COMPANY", role, projects: [] }]),
        ),
      ),
      http.get(`${API}/workspaces/10/members`, () => {
        calls.members += 1;
        return HttpResponse.json(
          ok([
            { user_id: 1, username: "alice", role: "OWNER" },
            { user_id: 2, username: "bora", role: "MEMBER" },
          ]),
        );
      }),
      http.get(`${API}/workspaces/10/invitations`, () => {
        calls.invitations += 1;
        return HttpResponse.json(ok([]));
      }),
    );
    return calls;
  }

  it("gives managers the members and invitations tabs with their counts", async () => {
    serveWorkspace("OWNER");
    renderWithQuery(
      <WorkspaceSettingsProvider workspaceSlug="acme">
        <MembersAwareSettingsView>page</MembersAwareSettingsView>
      </WorkspaceSettingsProvider>,
    );

    const members = await screen.findByRole("link", { name: /Üyeler/ });
    expect(members).toHaveAttribute("href", "/w/acme/settings/members");
    await waitFor(() => expect(members).toHaveTextContent("2"));
    expect(screen.getByRole("link", { name: /Bekleyen davetler/ })).toHaveAttribute(
      "href",
      "/w/acme/settings/invitations",
    );
  });

  it("gives a plain member neither tab and asks for no member data", async () => {
    const calls = serveWorkspace("MEMBER");
    renderWithQuery(
      <WorkspaceSettingsProvider workspaceSlug="acme">
        <MembersAwareSettingsView>page</MembersAwareSettingsView>
      </WorkspaceSettingsProvider>,
    );

    await screen.findByRole("link", { name: /Genel/ });
    expect(screen.queryByRole("link", { name: /Üyeler/ })).not.toBeInTheDocument();
    expect(screen.queryByRole("link", { name: /Bekleyen davetler/ })).not.toBeInTheDocument();
    expect(calls).toEqual({ members: 0, invitations: 0 });
  });
});
