import userEvent from "@testing-library/user-event";
import { http, HttpResponse } from "msw";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { screen, waitFor, within } from "@/test/rtl";
import { API, fail, ok, server } from "@/test/msw/server";
import { renderWithQuery } from "@/test/utils";
import { setLastUsedProject, getLastUsedProject } from "@/features/workspaces/hooks/lastProject";
import { signInAccount, workspace } from "../testing/fixtures";
import { ConvertToCompanyCard } from "./ConvertToCompanyCard";
import { LeaveWorkspaceCard } from "./LeaveWorkspaceCard";

const replace = vi.fn();
vi.mock("next/navigation", () => ({
  useRouter: () => ({ push: vi.fn(), replace }),
  usePathname: () => "/w/acme/settings",
  useSearchParams: () => new URLSearchParams(),
}));

const BETA = {
  id: 20,
  slug: "beta",
  name: "Beta Labs",
  type: "COMPANY",
  role: "MEMBER",
  projects: [{ id: 201, slug: "mobile", name: "Mobile App", role: "VIEWER" }],
};
const ACME = {
  id: 10,
  slug: "acme",
  name: "Acme Corp",
  type: "COMPANY",
  role: "MEMBER",
  projects: [],
};

describe("ConvertToCompanyCard", () => {
  beforeEach(() => signInAccount(1, "alice"));

  it("is for the owner of a personal workspace only", () => {
    const { unmount } = renderWithQuery(
      <ConvertToCompanyCard workspace={workspace({ type: "COMPANY" })} />,
    );
    expect(screen.queryByRole("button", { name: "Firma alanına çevir" })).not.toBeInTheDocument();
    unmount();
    const second = renderWithQuery(
      <ConvertToCompanyCard workspace={workspace({ type: "PERSONAL", role: "ADMIN" })} />,
    );
    expect(screen.queryByRole("button", { name: "Firma alanına çevir" })).not.toBeInTheDocument();
    second.unmount();
    renderWithQuery(<ConvertToCompanyCard workspace={workspace({ type: "PERSONAL" })} />);
    expect(screen.getByRole("button", { name: "Firma alanına çevir" })).toBeInTheDocument();
  });

  it("states that it cannot be undone and converts only after the confirmation", async () => {
    let converted = false;
    server.use(
      http.post(`${API}/workspaces/10/convert-to-company`, () => {
        converted = true;
        return HttpResponse.json(ok({ ...ACME, type: "COMPANY", role: "OWNER" }));
      }),
      http.get(`${API}/workspaces`, () =>
        HttpResponse.json(ok([{ ...ACME, type: "COMPANY", role: "OWNER" }])),
      ),
    );
    renderWithQuery(<ConvertToCompanyCard workspace={workspace({ type: "PERSONAL" })} />);
    const user = userEvent.setup();

    await user.click(screen.getByRole("button", { name: "Firma alanına çevir" }));
    const dialog = await screen.findByRole("alertdialog");
    expect(dialog).toHaveTextContent("geri alınamaz");
    expect(converted).toBe(false);
    expect(within(dialog).getByRole("button", { name: "Vazgeç" })).toHaveFocus();

    await user.click(within(dialog).getByRole("button", { name: "Firma alanına çevir" }));
    await waitFor(() => expect(converted).toBe(true));
  });

  it("explains ALREADY_COMPANY inside the dialog", async () => {
    server.use(
      http.post(`${API}/workspaces/10/convert-to-company`, () =>
        HttpResponse.json(fail("ALREADY_COMPANY", "English"), { status: 409 }),
      ),
    );
    renderWithQuery(<ConvertToCompanyCard workspace={workspace({ type: "PERSONAL" })} />);
    const user = userEvent.setup();

    await user.click(screen.getByRole("button", { name: "Firma alanına çevir" }));
    const dialog = await screen.findByRole("alertdialog");
    await user.click(within(dialog).getByRole("button", { name: "Firma alanına çevir" }));

    const alert = await within(dialog).findByRole("alert");
    expect(alert).toHaveTextContent("Bu çalışma alanı zaten bir firma alanı.");
    expect(alert).not.toHaveTextContent("English");
  });
});

describe("LeaveWorkspaceCard", () => {
  beforeEach(() => {
    replace.mockReset();
    signInAccount(2, "bora");
    localStorage.clear();
    sessionStorage.clear();
  });

  it("is not offered to an owner, who hands the workspace over first", () => {
    renderWithQuery(<LeaveWorkspaceCard workspace={workspace({ role: "OWNER" })} />);
    expect(
      screen.queryByRole("button", { name: "Çalışma alanından ayrıl" }),
    ).not.toBeInTheDocument();
  });

  it("does not offer a company-managed account a button the server always refuses", () => {
    renderWithQuery(
      <LeaveWorkspaceCard workspace={workspace({ role: "MEMBER", managed: true })} />,
    );

    expect(
      screen.queryByRole("button", { name: "Çalışma alanından ayrıl" }),
    ).not.toBeInTheDocument();
    expect(screen.getByText("Hesabınızı firma yönetiyor")).toBeInTheDocument();
    expect(screen.getByText(/Acme Corp firması açtı/)).toBeInTheDocument();
  });

  it("leaves, drops what it knew of the workspace and opens another one", async () => {
    let removed = false;
    server.use(
      http.delete(`${API}/workspaces/10/members/2`, () => {
        removed = true;
        return new HttpResponse(null, { status: 204 });
      }),
      http.get(`${API}/workspaces`, () => HttpResponse.json(ok([ACME, BETA]))),
    );
    setLastUsedProject({ workspaceSlug: "acme", projectSlug: "api" });
    const { client } = renderWithQuery(
      <LeaveWorkspaceCard workspace={workspace({ role: "MEMBER" })} />,
    );
    client.setQueryData(["workspaces", "2"], [ACME, BETA]);
    client.setQueryData(["workspaces", "2", "members", 10], [{ userId: 2 }]);
    const user = userEvent.setup();

    await user.click(screen.getByRole("button", { name: "Çalışma alanından ayrıl" }));
    const dialog = await screen.findByRole("alertdialog", {
      name: "Acme Corp çalışma alanından ayrıl?",
    });
    await user.click(within(dialog).getByRole("button", { name: "Ayrıl" }));

    await waitFor(() => expect(removed).toBe(true));
    await waitFor(() => expect(replace).toHaveBeenCalledWith("/w/beta/p/mobile/dashboard"));
    expect(client.getQueryData(["workspaces", "2", "members", 10])).toBeUndefined();
    expect(getLastUsedProject()).toBeNull();
  });

  it("says in words that a company-managed account cannot leave", async () => {
    server.use(
      http.delete(`${API}/workspaces/10/members/2`, () =>
        HttpResponse.json(fail("ACCOUNT_MANAGED", "English"), { status: 409 }),
      ),
    );
    renderWithQuery(<LeaveWorkspaceCard workspace={workspace({ role: "MEMBER" })} />);
    const user = userEvent.setup();

    await user.click(screen.getByRole("button", { name: "Çalışma alanından ayrıl" }));
    const dialog = await screen.findByRole("alertdialog");
    await user.click(within(dialog).getByRole("button", { name: "Ayrıl" }));

    const alert = await within(dialog).findByRole("alert");
    expect(alert).toHaveTextContent(
      /Bu hesabı bir firma yönetiyor; başka bir çalışma alanına katılamaz/,
    );
    expect(alert).not.toHaveTextContent("English");
    expect(replace).not.toHaveBeenCalled();
  });
});
