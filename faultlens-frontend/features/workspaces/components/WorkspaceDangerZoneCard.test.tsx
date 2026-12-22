import userEvent from "@testing-library/user-event";
import { http, HttpResponse } from "msw";
import toast from "react-hot-toast";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { screen, waitFor, within } from "@/test/rtl";
import { API, fail, ok, server } from "@/test/msw/server";
import { createTestQueryClient, renderWithQuery, signInAs } from "@/test/utils";
import { memberKeys } from "@/features/members/api/useMembers";
import { workspaceKeys } from "../api/useWorkspacesQuery";
import { clearLastUsedProject, getLastUsedProject, setLastUsedProject } from "../hooks/lastProject";
import type { Workspace } from "../types/workspace.types";
import { WorkspaceDangerZoneCard } from "./WorkspaceDangerZoneCard";

const replace = vi.fn();
vi.mock("next/navigation", () => ({
  useRouter: () => ({ push: vi.fn(), replace }),
  usePathname: () => "/w/acme/settings",
  useSearchParams: () => new URLSearchParams(),
}));

const companyWorkspace: Workspace = {
  id: 10,
  slug: "acme",
  name: "Acme Corp",
  type: "COMPANY",
  role: "OWNER",
  managed: false,
  allowHostSources: false,
  projects: [{ id: 101, slug: "default", name: "Default", role: "ADMIN" }],
};

const otherWorkspace: Workspace = {
  id: 20,
  slug: "beta",
  name: "Beta Labs",
  type: "PERSONAL",
  role: "OWNER",
  managed: false,
  allowHostSources: false,
  projects: [{ id: 201, slug: "general", name: "Genel", role: "ADMIN" }],
};

const defaultAuthConfig = {
  registration_enabled: true,
  google_enabled: false,
  password_reset_enabled: true,
  workspace_restore_days: 30,
};

function formatTrDate(input: Date | string): string {
  const date = typeof input === "string" ? new Date(input) : input;
  return new Intl.DateTimeFormat("tr", {
    dateStyle: "medium",
    timeZone: "Europe/Istanbul",
  }).format(date);
}

describe("WorkspaceDangerZoneCard", () => {
  beforeEach(() => {
    replace.mockReset();
    clearLastUsedProject();
    signInAs("ADMIN", "alice");
    vi.spyOn(toast, "success").mockImplementation(() => "");
    vi.spyOn(toast, "error").mockImplementation(() => "");
    server.use(
      http.get(`${API}/workspaces`, () => HttpResponse.json(ok([]))),
      http.get(`${API}/workspaces/deleted`, () => HttpResponse.json(ok([]))),
      http.get(`${API}/auth/config`, () => HttpResponse.json(ok(defaultAuthConfig))),
    );
  });

  it("renders only for the OWNER of a non-default COMPANY workspace", () => {
    const { rerender } = renderWithQuery(<WorkspaceDangerZoneCard workspace={companyWorkspace} />);
    expect(screen.getByRole("heading", { name: "Tehlikeli bölge" })).toBeInTheDocument();

    rerender(<WorkspaceDangerZoneCard workspace={{ ...companyWorkspace, role: "ADMIN" }} />);
    expect(screen.queryByRole("heading", { name: "Tehlikeli bölge" })).not.toBeInTheDocument();

    rerender(<WorkspaceDangerZoneCard workspace={{ ...companyWorkspace, role: "MEMBER" }} />);
    expect(screen.queryByRole("heading", { name: "Tehlikeli bölge" })).not.toBeInTheDocument();

    rerender(<WorkspaceDangerZoneCard workspace={{ ...companyWorkspace, type: "PERSONAL" }} />);
    expect(screen.queryByRole("heading", { name: "Tehlikeli bölge" })).not.toBeInTheDocument();

    rerender(<WorkspaceDangerZoneCard workspace={{ ...companyWorkspace, id: 1 }} />);
    expect(screen.queryByRole("heading", { name: "Tehlikeli bölge" })).not.toBeInTheDocument();
  });

  it("explains immediate access stop, configurable restore window, and disabled sources, and requires typing the name", async () => {
    server.use(
      http.get(`${API}/auth/config`, () =>
        HttpResponse.json(ok({ ...defaultAuthConfig, workspace_restore_days: 14 })),
      ),
    );
    const user = userEvent.setup();
    renderWithQuery(<WorkspaceDangerZoneCard workspace={companyWorkspace} />);

    expect(await screen.findByText(/14 gün boyunca geri yükleyebilirsiniz/)).toBeInTheDocument();

    await user.click(screen.getByRole("button", { name: "Çalışma alanını sil" }));
    const dialog = await screen.findByRole("alertdialog", { name: /Acme Corp/ });

    expect(within(dialog).getByRole("button", { name: "Vazgeç" })).toHaveFocus();
    expect(within(dialog).getByText(/erişim anında durur/)).toBeInTheDocument();
    expect(within(dialog).getByText(/14 gün boyunca/)).toBeInTheDocument();
    expect(within(dialog).getByText(/devre dışı kalır/)).toBeInTheDocument();

    const confirm = within(dialog).getByRole("button", { name: "Çalışma alanını sil" });
    expect(confirm).toBeDisabled();

    const input = within(dialog).getByLabelText(/Onaylamak için çalışma alanı adını yazın/);
    await user.type(input, "acme corp");
    expect(confirm).toBeDisabled(); // case-sensitive

    await user.clear(input);
    await user.type(input, "Acme Corp");
    expect(confirm).toBeEnabled();
  });

  it("computes the purge date when the dialog opens rather than at page mount", async () => {
    const dayMs = 24 * 60 * 60 * 1000;
    const mountTime = Date.UTC(2026, 0, 1, 12, 0, 0);
    const openTime = Date.UTC(2026, 0, 6, 12, 0, 0);
    let currentNow = mountTime;
    const nowSpy = vi.spyOn(Date, "now").mockImplementation(() => currentNow);

    try {
      const user = userEvent.setup();
      renderWithQuery(<WorkspaceDangerZoneCard workspace={companyWorkspace} />);
      expect(await screen.findByText(/30 gün boyunca geri yükleyebilirsiniz/)).toBeInTheDocument();

      // Advance clock by 5 days before opening the dialog.
      currentNow = openTime;
      await user.click(screen.getByRole("button", { name: "Çalışma alanını sil" }));
      const dialog = await screen.findByRole("alertdialog", { name: /Acme Corp/ });

      const expectedOpenDate = formatTrDate(new Date(openTime + 30 * dayMs));
      const staleMountDate = formatTrDate(new Date(mountTime + 30 * dayMs));
      expect(within(dialog).getByText(expectedOpenDate, { exact: false })).toBeInTheDocument();
      expect(within(dialog).queryByText(staleMountDate, { exact: false })).not.toBeInTheDocument();
    } finally {
      nowSpy.mockRestore();
    }
  });

  it("deletes the workspace, switches to another accessible workspace, drops cached workspace data, and shows the server purge date in the toast", async () => {
    const seen: Array<{ confirmName: string | null }> = [];
    const purgeAfter = "2026-12-31T10:00:00Z";
    server.use(
      http.delete(`${API}/workspaces/10`, ({ request }) => {
        seen.push({ confirmName: new URL(request.url).searchParams.get("confirm_name") });
        return new HttpResponse(null, { status: 204 });
      }),
      http.get(`${API}/workspaces/deleted`, () =>
        HttpResponse.json(
          ok([
            {
              id: 10,
              slug: "acme",
              name: "Acme Corp",
              type: "COMPANY",
              deleted_at: "2026-12-01T10:00:00Z",
              purge_after: purgeAfter,
            },
          ]),
        ),
      ),
    );

    setLastUsedProject({ workspaceSlug: "acme", projectSlug: "default" });
    const client = createTestQueryClient();
    client.setQueryData(workspaceKeys.list("alice"), [companyWorkspace, otherWorkspace]);
    client.setQueryData(memberKeys.members("alice", 10), [{ userId: 1 }]);
    client.setQueryData(memberKeys.invitations("alice", 10), [{ id: 1 }]);
    client.setQueryData(workspaceKeys.usage("alice", 10), { unlimited: false });

    const user = userEvent.setup();
    renderWithQuery(<WorkspaceDangerZoneCard workspace={companyWorkspace} />, client);

    await user.click(screen.getByRole("button", { name: "Çalışma alanını sil" }));
    const dialog = await screen.findByRole("alertdialog");
    await user.type(within(dialog).getByLabelText(/Onaylamak için/), "Acme Corp");
    await user.click(within(dialog).getByRole("button", { name: "Çalışma alanını sil" }));

    await waitFor(() => expect(replace).toHaveBeenCalledWith("/w/beta/p/general/dashboard"));
    expect(seen).toEqual([{ confirmName: "Acme Corp" }]);
    expect(getLastUsedProject()).toBeNull();
    expect(client.getQueryData(memberKeys.members("alice", 10))).toBeUndefined();
    expect(client.getQueryData(memberKeys.invitations("alice", 10))).toBeUndefined();
    expect(client.getQueryData(workspaceKeys.usage("alice", 10))).toBeUndefined();
    await waitFor(() =>
      expect(toast.success).toHaveBeenCalledWith(expect.stringContaining(formatTrDate(purgeAfter))),
    );
  });

  it("redirects to /account when no other workspace remains and falls back to configured restore days when deleted list fails", async () => {
    server.use(
      http.get(`${API}/auth/config`, () =>
        HttpResponse.json(ok({ ...defaultAuthConfig, workspace_restore_days: 14 })),
      ),
      http.delete(`${API}/workspaces/10`, () => new HttpResponse(null, { status: 204 })),
      http.get(`${API}/workspaces/deleted`, () =>
        HttpResponse.json(fail("INTERNAL_ERROR", "boom"), { status: 500 }),
      ),
    );
    const client = createTestQueryClient();
    client.setQueryData(workspaceKeys.list("alice"), [companyWorkspace]);

    const user = userEvent.setup();
    renderWithQuery(<WorkspaceDangerZoneCard workspace={companyWorkspace} />, client);
    expect(await screen.findByText(/14 gün boyunca/)).toBeInTheDocument();

    await user.click(screen.getByRole("button", { name: "Çalışma alanını sil" }));
    const dialog = await screen.findByRole("alertdialog");
    await user.type(within(dialog).getByLabelText(/Onaylamak için/), "Acme Corp");
    await user.click(within(dialog).getByRole("button", { name: "Çalışma alanını sil" }));

    await waitFor(() => expect(replace).toHaveBeenCalledWith("/account"));
    await waitFor(() =>
      expect(toast.success).toHaveBeenCalledWith(expect.stringContaining("14 gün içinde")),
    );
  });

  it("navigates away and invalidates workspace queries when deletion answers WORKSPACE_NOT_FOUND (404)", async () => {
    let listFetches = 0;
    server.use(
      http.get(`${API}/workspaces`, () => {
        listFetches += 1;
        return HttpResponse.json(ok([otherWorkspace]));
      }),
      http.delete(`${API}/workspaces/10`, () =>
        HttpResponse.json(fail("WORKSPACE_NOT_FOUND", "not found"), { status: 404 }),
      ),
    );
    setLastUsedProject({ workspaceSlug: "acme", projectSlug: "default" });
    const client = createTestQueryClient();
    client.setQueryData(workspaceKeys.list("alice"), [companyWorkspace, otherWorkspace]);
    client.setQueryData(memberKeys.members("alice", 10), [{ userId: 1 }]);

    const user = userEvent.setup();
    renderWithQuery(<WorkspaceDangerZoneCard workspace={companyWorkspace} />, client);

    await user.click(screen.getByRole("button", { name: "Çalışma alanını sil" }));
    const dialog = await screen.findByRole("alertdialog");
    await user.type(within(dialog).getByLabelText(/Onaylamak için/), "Acme Corp");
    await user.click(within(dialog).getByRole("button", { name: "Çalışma alanını sil" }));

    await waitFor(() => expect(replace).toHaveBeenCalledWith("/w/beta/p/general/dashboard"));
    expect(getLastUsedProject()).toBeNull();
    expect(client.getQueryData(memberKeys.members("alice", 10))).toBeUndefined();
    expect(toast.error).toHaveBeenCalledWith("Bu çalışma alanı bulunamadı veya zaten silinmiş.");
    const listState = client.getQueryState(workspaceKeys.list("alice"));
    expect(listState?.isInvalidated || listFetches > 0).toBe(true);
  });

  it("navigates away and invalidates workspace queries when deletion answers 403", async () => {
    server.use(
      http.delete(`${API}/workspaces/10`, () =>
        HttpResponse.json(fail("ACCESS_DENIED", "Only an owner can delete the workspace"), {
          status: 403,
        }),
      ),
    );
    const client = createTestQueryClient();
    client.setQueryData(workspaceKeys.list("alice"), [companyWorkspace, otherWorkspace]);

    const user = userEvent.setup();
    renderWithQuery(<WorkspaceDangerZoneCard workspace={companyWorkspace} />, client);

    await user.click(screen.getByRole("button", { name: "Çalışma alanını sil" }));
    const dialog = await screen.findByRole("alertdialog");
    await user.type(within(dialog).getByLabelText(/Onaylamak için/), "Acme Corp");
    await user.click(within(dialog).getByRole("button", { name: "Çalışma alanını sil" }));

    await waitFor(() => expect(replace).toHaveBeenCalledWith("/w/beta/p/general/dashboard"));
    expect(toast.error).toHaveBeenCalledWith("Only an owner can delete the workspace");
    await waitFor(() => expect(screen.queryByRole("alertdialog")).not.toBeInTheDocument());
    expect(client.getQueryState(workspaceKeys.list("alice"))?.isInvalidated).toBe(true);
  });

  it("shows CONFIRMATION_MISMATCH as a field error and keeps the dialog open", async () => {
    server.use(
      http.delete(`${API}/workspaces/10`, () =>
        HttpResponse.json(fail("CONFIRMATION_MISMATCH", "mismatch"), { status: 400 }),
      ),
    );
    const user = userEvent.setup();
    renderWithQuery(<WorkspaceDangerZoneCard workspace={companyWorkspace} />);

    await user.click(screen.getByRole("button", { name: "Çalışma alanını sil" }));
    const dialog = await screen.findByRole("alertdialog");
    await user.type(within(dialog).getByLabelText(/Onaylamak için/), "Acme Corp");
    await user.click(within(dialog).getByRole("button", { name: "Çalışma alanını sil" }));

    expect(
      await within(dialog).findByText("Yazdığınız ad çalışma alanının adıyla aynı değil."),
    ).toBeInTheDocument();
    expect(replace).not.toHaveBeenCalled();
  });

  it("shows DEFAULT_WORKSPACE_PROTECTED as an alert banner inside the dialog", async () => {
    server.use(
      http.delete(`${API}/workspaces/10`, () =>
        HttpResponse.json(fail("DEFAULT_WORKSPACE_PROTECTED", "protected"), { status: 409 }),
      ),
    );
    const user = userEvent.setup();
    renderWithQuery(<WorkspaceDangerZoneCard workspace={companyWorkspace} />);

    await user.click(screen.getByRole("button", { name: "Çalışma alanını sil" }));
    const dialog = await screen.findByRole("alertdialog");
    await user.type(within(dialog).getByLabelText(/Onaylamak için/), "Acme Corp");
    await user.click(within(dialog).getByRole("button", { name: "Çalışma alanını sil" }));

    expect(await within(dialog).findByRole("alert")).toHaveTextContent(
      "Kurulumun varsayılan çalışma alanı silinemez.",
    );
  });
});
