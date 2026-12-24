import userEvent from "@testing-library/user-event";
import { delay, http, HttpResponse } from "msw";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { MESSAGES } from "@/messages";
import { screen, waitFor, within } from "@/test/rtl";
import { API, fail, ok, server } from "@/test/msw/server";
import { renderWithQuery } from "@/test/utils";
import { memberWire, signInAccount, workspace } from "../testing/fixtures";
import { MembersPanel } from "./MembersPanel";

const replace = vi.fn();
vi.mock("next/navigation", () => ({
  useRouter: () => ({ push: vi.fn(), replace }),
  usePathname: () => "/w/acme/settings/members",
  useSearchParams: () => new URLSearchParams(),
}));

const OWNER = memberWire({ user_id: 1, username: "alice", email: "alice@acme.com", role: "OWNER" });
const PLAIN = memberWire({ user_id: 2, username: "bora" });
const STAFF = memberWire({
  user_id: 4,
  username: "staff.one",
  email: null,
  managed: true,
  must_change_password: true,
});

function serve(members: unknown[]) {
  server.use(http.get(`${API}/workspaces/10/members`, () => HttpResponse.json(ok(members))));
}

async function openMenu(name: RegExp | string) {
  const user = userEvent.setup();
  await user.click(await screen.findByRole("button", { name }));
  return user;
}

describe("MembersPanel", () => {
  beforeEach(() => {
    replace.mockReset();
    signInAccount(1, "alice");
  });

  it("shows a skeleton while loading and the table afterwards", async () => {
    serve([OWNER, PLAIN, STAFF]);
    renderWithQuery(<MembersPanel workspace={workspace()} />);

    expect(screen.getByRole("status")).toHaveAttribute("aria-busy", "true");
    const table = await screen.findByRole("table", { name: "Çalışma alanı üyeleri" });
    expect(within(table).getAllByRole("row")).toHaveLength(4);
    expect(within(table).getByText("bora")).toBeInTheDocument();
    expect(within(table).getByText("Firma hesabı")).toBeInTheDocument();
    expect(within(table).getByText("İlk girişte şifre değiştirecek")).toBeInTheDocument();
    expect(within(table).getByText("Sen")).toBeInTheDocument();
  });

  it("marks the address of a staff account as unconfirmed until its holder confirms it", async () => {
    serve([OWNER, { ...STAFF, pending_email: "staff@acme.com" }]);
    renderWithQuery(<MembersPanel workspace={workspace()} />);

    expect(await screen.findByText("Onay bekliyor: staff@acme.com")).toBeInTheDocument();
    expect(screen.queryByText("E-posta yok")).not.toBeInTheDocument();
  });

  it("explains a failed load and tries again", async () => {
    let calls = 0;
    server.use(
      http.get(`${API}/workspaces/10/members`, () => {
        calls += 1;
        return calls === 1
          ? HttpResponse.json(fail("INTERNAL_ERROR", "boom"), { status: 500 })
          : HttpResponse.json(ok([OWNER]));
      }),
    );
    renderWithQuery(<MembersPanel workspace={workspace()} />);

    expect(await screen.findByText("Üyeler yüklenemedi")).toBeInTheDocument();
    await userEvent.setup().click(screen.getByRole("button", { name: /tekrar dene/i }));
    expect(await screen.findByRole("table")).toBeInTheDocument();
  });

  it("offers staff and invitation in a company workspace", async () => {
    serve([OWNER]);
    renderWithQuery(<MembersPanel workspace={workspace()} />);

    expect(await screen.findByRole("button", { name: "Personel ekle" })).toBeInTheDocument();
    expect(screen.getByRole("button", { name: "Davet et" })).toBeInTheDocument();
  });

  it("offers only the shared invitation in a personal workspace, and says how to get staff accounts", async () => {
    serve([OWNER]);
    renderWithQuery(<MembersPanel workspace={workspace({ type: "PERSONAL" })} />);

    expect(await screen.findByRole("button", { name: "Ortak davet et" })).toBeInTheDocument();
    expect(screen.queryByRole("button", { name: "Personel ekle" })).not.toBeInTheDocument();
    expect(screen.getByRole("note")).toHaveTextContent(/firma alanına çevir/i);
    expect(screen.getByRole("link", { name: "Firma alanına çevir" })).toHaveAttribute(
      "href",
      "/w/acme/settings",
    );
  });

  it("does not point an admin of a personal workspace to the conversion only an owner may do", async () => {
    serve([OWNER]);
    renderWithQuery(<MembersPanel workspace={workspace({ type: "PERSONAL", role: "ADMIN" })} />);

    await screen.findByRole("table");
    expect(screen.queryByRole("link", { name: "Firma alanına çevir" })).not.toBeInTheDocument();
  });

  it("offers an owner every action on a plain member but a password reset", async () => {
    serve([OWNER, PLAIN]);
    renderWithQuery(<MembersPanel workspace={workspace()} />);

    await openMenu("bora için işlemler");
    expect(screen.getByRole("menuitem", { name: "Rol ve erişimi düzenle" })).toBeInTheDocument();
    expect(screen.getByRole("menuitem", { name: "Sahipliği devret" })).toBeInTheDocument();
    expect(screen.getByRole("menuitem", { name: "Üyeyi çıkar" })).toBeInTheDocument();
    expect(screen.queryByRole("menuitem", { name: "Şifreyi sıfırla" })).not.toBeInTheDocument();
  });

  it("offers the password reset only on accounts the company manages", async () => {
    serve([OWNER, PLAIN, STAFF]);
    renderWithQuery(<MembersPanel workspace={workspace()} />);

    await openMenu("staff.one için işlemler");
    expect(screen.getByRole("menuitem", { name: "Şifreyi sıfırla" })).toBeInTheDocument();
    expect(screen.getByRole("menuitem", { name: "Hesabı kapat ve çıkar" })).toBeInTheDocument();
  });

  it("gives an admin nothing for owners and other admins", async () => {
    serve([OWNER, memberWire({ user_id: 7, username: "dana", role: "ADMIN" }), PLAIN]);
    signInAccount(3, "chris");
    renderWithQuery(<MembersPanel workspace={workspace({ role: "ADMIN" })} />);

    await screen.findByRole("table");
    expect(screen.queryByRole("button", { name: "alice için işlemler" })).not.toBeInTheDocument();
    expect(screen.queryByRole("button", { name: "dana için işlemler" })).not.toBeInTheDocument();
    expect(screen.getByRole("button", { name: "bora için işlemler" })).toBeInTheDocument();
  });

  it("names the projects of a member in the row, not only in a tooltip", async () => {
    serve([
      OWNER,
      memberWire({
        user_id: 2,
        username: "bora",
        project_roles: [
          { project_id: 101, role: "VIEWER" },
          { project_id: 102, role: "MEMBER" },
        ],
      }),
    ]);
    renderWithQuery(<MembersPanel workspace={workspace()} />);

    expect(await screen.findByText(/API Service \(İzleyici\), Web App/)).toBeInTheDocument();
    expect(screen.getByText("Tüm projeler")).toBeInTheDocument();
  });

  it("shows leaving as unavailable for the last owner, with the reason", async () => {
    serve([OWNER, PLAIN]);
    renderWithQuery(<MembersPanel workspace={workspace()} />);

    await openMenu("alice için işlemler");
    const leave = screen.getByRole("menuitem", { name: /Çalışma alanından ayrıl/ });
    expect(leave).toHaveAttribute("aria-disabled", "true");
    expect(leave).toHaveTextContent("Önce sahipliği devret");
  });

  it("lets the keyboard into the sole owner's menu and out of it again", async () => {
    serve([OWNER, PLAIN]);
    renderWithQuery(<MembersPanel workspace={workspace()} />);

    const user = await openMenu("alice için işlemler");
    // The only item says why it is unavailable and has the focus: it can be read and left.
    const leave = screen.getByRole("menuitem", { name: /Çalışma alanından ayrıl/ });
    expect(leave).toHaveFocus();
    await user.keyboard("{Enter}");
    expect(screen.queryByRole("alertdialog")).not.toBeInTheDocument();

    await user.keyboard("{Escape}");
    expect(screen.queryByRole("menu")).not.toBeInTheDocument();
    expect(screen.getByRole("button", { name: "alice için işlemler" })).toHaveFocus();
  });

  it("removes an invited member after one confirmation", async () => {
    serve([OWNER, PLAIN]);
    let removed = false;
    server.use(
      http.delete(`${API}/workspaces/10/members/2`, () => {
        removed = true;
        return new HttpResponse(null, { status: 204 });
      }),
    );
    renderWithQuery(<MembersPanel workspace={workspace()} />);

    const user = await openMenu("bora için işlemler");
    await user.click(screen.getByRole("menuitem", { name: "Üyeyi çıkar" }));
    const dialog = await screen.findByRole("alertdialog", {
      name: "bora çalışma alanından çıkarılsın mı?",
    });
    expect(within(dialog).queryByRole("textbox")).not.toBeInTheDocument();
    expect(dialog).not.toHaveTextContent("kalıcı olarak kapatır");
    expect(within(dialog).getByRole("button", { name: "Vazgeç" })).toHaveFocus();

    await user.click(within(dialog).getByRole("button", { name: "Üyeyi çıkar" }));
    await waitFor(() => expect(removed).toBe(true));
    await waitFor(() => expect(screen.queryByRole("alertdialog")).not.toBeInTheDocument());
  });

  it("closes a managed account only after its username is typed, and says it cannot be undone", async () => {
    serve([OWNER, STAFF]);
    let removed = false;
    server.use(
      http.delete(`${API}/workspaces/10/members/4`, () => {
        removed = true;
        return new HttpResponse(null, { status: 204 });
      }),
    );
    renderWithQuery(<MembersPanel workspace={workspace()} />);

    const user = await openMenu("staff.one için işlemler");
    await user.click(screen.getByRole("menuitem", { name: "Hesabı kapat ve çıkar" }));
    const dialog = await screen.findByRole("alertdialog", {
      name: "staff.one hesabı kapatılsın mı?",
    });
    expect(dialog).toHaveTextContent("Bu işlem geri alınamaz.");
    // A screen reader hears the effects with the title, not only the one-line description.
    expect(dialog).toHaveAccessibleDescription(expect.stringContaining("Bu işlem geri alınamaz."));
    const confirm = within(dialog).getByRole("button", { name: "Hesabı kapat ve çıkar" });
    expect(confirm).toBeDisabled();

    await user.type(within(dialog).getByRole("textbox"), "staff.one");
    expect(confirm).toBeEnabled();
    await user.click(confirm);
    await waitFor(() => expect(removed).toBe(true));
  });

  it("keeps a failed removal open with the reason and no raw server text", async () => {
    serve([OWNER, PLAIN]);
    server.use(
      http.delete(`${API}/workspaces/10/members/2`, () =>
        HttpResponse.json(fail("LAST_OWNER", "The last owner cannot be removed"), { status: 409 }),
      ),
    );
    renderWithQuery(<MembersPanel workspace={workspace()} />);

    const user = await openMenu("bora için işlemler");
    await user.click(screen.getByRole("menuitem", { name: "Üyeyi çıkar" }));
    const dialog = await screen.findByRole("alertdialog");
    await user.click(within(dialog).getByRole("button", { name: "Üyeyi çıkar" }));

    const alert = await within(dialog).findByRole("alert");
    expect(alert).toHaveTextContent("Son sahip ayrılamaz, çıkarılamaz ya da rolü düşürülemez.");
    expect(alert).not.toHaveTextContent("The last owner");
    expect(screen.getByRole("alertdialog")).toBeInTheDocument();
  });

  it("reloads the list when the server says the member is already gone", async () => {
    let lists = 0;
    server.use(
      http.get(`${API}/workspaces/10/members`, () => {
        lists += 1;
        return HttpResponse.json(ok(lists === 1 ? [OWNER, PLAIN] : [OWNER]));
      }),
      http.delete(`${API}/workspaces/10/members/2`, () =>
        HttpResponse.json(fail("MEMBER_NOT_FOUND", "gone"), { status: 404 }),
      ),
    );
    renderWithQuery(<MembersPanel workspace={workspace()} />);

    const user = await openMenu("bora için işlemler");
    await user.click(screen.getByRole("menuitem", { name: "Üyeyi çıkar" }));
    const dialog = await screen.findByRole("alertdialog");
    await user.click(within(dialog).getByRole("button", { name: "Üyeyi çıkar" }));

    expect(await within(dialog).findByRole("alert")).toHaveTextContent("Liste güncellendi");
    await waitFor(() => expect(lists).toBe(2));
    await waitFor(() => expect(screen.queryByText("bora")).not.toBeInTheDocument());
  });

  it("hands ownership over and says what happens to the caller and to a managed account", async () => {
    serve([OWNER, STAFF]);
    let body: unknown;
    server.use(
      http.post(`${API}/workspaces/10/transfer-ownership`, async ({ request }) => {
        body = await request.json();
        return HttpResponse.json(ok({}));
      }),
    );
    renderWithQuery(<MembersPanel workspace={workspace()} />);

    const user = await openMenu("staff.one için işlemler");
    await user.click(screen.getByRole("menuitem", { name: "Sahipliği devret" }));
    const dialog = await screen.findByRole("alertdialog", {
      name: "Sahipliği staff.one kişisine devret?",
    });
    expect(dialog).toHaveTextContent("siz yönetici olarak kalırsınız");
    expect(dialog).toHaveTextContent("firmadan bağımsız olur");

    await user.click(within(dialog).getByRole("button", { name: "Sahipliği devret" }));
    await waitFor(() => expect(body).toEqual({ user_id: 4 }));
  });

  it("opens the staff form from the button", async () => {
    serve([OWNER]);
    renderWithQuery(<MembersPanel workspace={workspace()} />);

    await userEvent.setup().click(await screen.findByRole("button", { name: "Personel ekle" }));
    expect(await screen.findByRole("dialog", { name: "Personel hesabı ekle" })).toBeInTheDocument();
  });

  it("places the member-invite help button beside the h2 without changing its name", async () => {
    serve([OWNER]);
    renderWithQuery(<MembersPanel workspace={workspace()} />);

    await screen.findByRole("table");
    const heading = screen.getByRole("heading", { level: 2, name: "Üyeler1 üye" });
    const help = screen.getByRole("button", {
      name: `Yardım: ${MESSAGES.tr.help.topics["member-invite"].title}`,
    });
    expect(heading).toHaveAccessibleName("Üyeler1 üye");
    expect(heading).not.toContainElement(help);
    expect(heading.parentElement).toContainElement(help);
  });

  describe("an admin who lost access while the page was open", () => {
    it.each([
      ["ACCESS_DENIED", 403],
      ["WORKSPACE_NOT_FOUND", 404],
    ])(
      "reloads the workspace list once on %s, so the page follows the new role",
      async (code, status) => {
        let requests = 0;
        server.use(
          http.get(`${API}/workspaces/10/members`, async () => {
            requests += 1;
            // A real round trip: the list shows "loading" between two refusals, as in a browser.
            await delay(20);
            return HttpResponse.json(fail(code, "English"), { status });
          }),
        );
        const { client } = renderWithQuery(<MembersPanel workspace={workspace()} />);
        const invalidate = vi.spyOn(client, "invalidateQueries");

        await waitFor(() => expect(invalidate).toHaveBeenCalledWith({ queryKey: ["workspaces"] }));
        // Reloading the workspaces reloads this list too; its answer is the same refusal. That must not
        // start another round (a refetch loop).
        await waitFor(() => expect(requests).toBeGreaterThanOrEqual(2));
        await new Promise((resolve) => setTimeout(resolve, 150));
        expect(requests).toBe(2);
        expect(
          invalidate.mock.calls.filter(([filters]) => filters?.queryKey?.[0] === "workspaces"),
        ).toHaveLength(1);
      },
    );

    it("leaves the workspace list alone for other failures", async () => {
      server.use(
        http.get(`${API}/workspaces/10/members`, () =>
          HttpResponse.json(fail("INTERNAL_ERROR", "boom"), { status: 500 }),
        ),
      );
      const { client } = renderWithQuery(<MembersPanel workspace={workspace()} />);
      const invalidate = vi.spyOn(client, "invalidateQueries");

      await waitFor(() => expect(client.isFetching()).toBe(0));
      await new Promise((resolve) => setTimeout(resolve, 100));
      expect(invalidate).not.toHaveBeenCalled();
    });
  });
});
