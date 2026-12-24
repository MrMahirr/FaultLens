import userEvent from "@testing-library/user-event";
import { http, HttpResponse } from "msw";
import toast from "react-hot-toast";
import { useState } from "react";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { MESSAGES } from "@/messages";
import { screen, waitFor, within } from "@/test/rtl";
import { API, fail, ok, server } from "@/test/msw/server";
import { createTestQueryClient, renderWithQuery } from "@/test/utils";
import { memberWire, signInAccount, workspace } from "../testing/fixtures";
import { CreateStaffModal } from "./CreateStaffModal";

vi.mock("next/navigation", () => ({
  useRouter: () => ({ push: vi.fn(), replace: vi.fn() }),
  usePathname: () => "/w/acme/settings/members",
  useSearchParams: () => new URLSearchParams(),
}));

function renderModal(onClose = vi.fn()) {
  const client = createTestQueryClient();
  const view = renderWithQuery(
    <CreateStaffModal workspace={workspace()} isOpen onClose={onClose} />,
    client,
  );
  return { ...view, client, onClose };
}

/** Everything the client holds in memory, as text: queries, mutations, their variables and results. */
function cacheDump(client: ReturnType<typeof createTestQueryClient>): string {
  return JSON.stringify({
    queries: client
      .getQueryCache()
      .getAll()
      .map((q) => ({ key: q.queryKey, data: q.state.data })),
    mutations: client
      .getMutationCache()
      .getAll()
      .map((m) => ({
        key: m.options.mutationKey,
        variables: m.state.variables,
        data: m.state.data,
      })),
  });
}

describe("CreateStaffModal", () => {
  beforeEach(() => signInAccount(1, "alice"));

  it("creates the account with a browser-made password and shows it once", async () => {
    let body: Record<string, unknown> = {};
    server.use(
      http.post(`${API}/workspaces/10/staff`, async ({ request }) => {
        body = (await request.json()) as Record<string, unknown>;
        return HttpResponse.json(
          ok(memberWire({ user_id: 9, username: "staff.new", managed: true })),
          {
            status: 201,
          },
        );
      }),
    );
    const { client, onClose } = renderModal();
    const user = userEvent.setup();

    await user.type(screen.getByLabelText(/Kullanıcı adı/), "Staff.New");
    await user.click(screen.getByRole("button", { name: "Hesabı aç" }));

    const shown = await screen.findByTestId("temporary-password");
    const password = shown.textContent ?? "";
    expect(body).toMatchObject({ username: "staff.new", role: "MEMBER", project_roles: [] });
    expect(body.temporary_password).toBe(password);
    expect(password).toHaveLength(16);
    expect(screen.getByText(/bir daha gösterilmeyecek/)).toBeInTheDocument();
    // No way to dismiss it by accident: no close icon, and the backdrop does not close it.
    expect(screen.queryByRole("button", { name: /^Kapat$/ })).not.toBeInTheDocument();

    // The password is nowhere in the client's memory: no query, no mutation, no variables.
    expect(cacheDump(client)).not.toContain(password);

    await user.click(screen.getByRole("button", { name: "Şifreyi aldım, kapat" }));
    expect(onClose).toHaveBeenCalledTimes(1);
  });

  it("keeps the one-time password on screen: Esc and the backdrop do nothing, the dialog has a name and focus", async () => {
    server.use(
      http.post(`${API}/workspaces/10/staff`, () =>
        HttpResponse.json(ok(memberWire({ user_id: 9, username: "staff.new" })), { status: 201 }),
      ),
    );
    const { onClose } = renderModal();
    const user = userEvent.setup();
    await user.type(screen.getByLabelText(/Kullanıcı adı/), "staff.new");
    await user.click(screen.getByRole("button", { name: "Hesabı aç" }));
    await screen.findByTestId("temporary-password");

    expect(screen.getByRole("dialog", { name: "staff.new için hesap hazır" })).toBeInTheDocument();
    await waitFor(() =>
      expect(screen.getByRole("button", { name: "Şifreyi kopyala" })).toHaveFocus(),
    );

    await user.keyboard("{Escape}");
    await user.pointer({
      keys: "[MouseLeft]",
      target: document.querySelector(".scrim") as Element,
    });
    expect(onClose).not.toHaveBeenCalled();
    expect(screen.getByTestId("temporary-password")).toBeInTheDocument();

    await user.click(screen.getByRole("button", { name: "Şifreyi aldım, kapat" }));
    expect(onClose).toHaveBeenCalledTimes(1);
  });

  it("copies the password to the clipboard", async () => {
    server.use(
      http.post(`${API}/workspaces/10/staff`, () =>
        HttpResponse.json(ok(memberWire({ user_id: 9, username: "staff.new" })), { status: 201 }),
      ),
    );
    const user = userEvent.setup();
    renderModal();
    await user.type(screen.getByLabelText(/Kullanıcı adı/), "staff.new");
    await user.click(screen.getByRole("button", { name: "Hesabı aç" }));
    const password = (await screen.findByTestId("temporary-password")).textContent;

    await user.click(screen.getByRole("button", { name: "Şifreyi kopyala" }));
    expect(await navigator.clipboard.readText()).toBe(password);
  });

  it("says so when the clipboard refuses, and leaves the password on screen to copy by hand", async () => {
    server.use(
      http.post(`${API}/workspaces/10/staff`, () =>
        HttpResponse.json(ok(memberWire({ user_id: 9, username: "staff.new" })), { status: 201 }),
      ),
    );
    const user = userEvent.setup();
    renderModal();
    await user.type(screen.getByLabelText(/Kullanıcı adı/), "staff.new");
    await user.click(screen.getByRole("button", { name: "Hesabı aç" }));
    const password = (await screen.findByTestId("temporary-password")).textContent;
    const toastError = vi.spyOn(toast, "error");
    const write = vi.spyOn(navigator.clipboard, "writeText").mockRejectedValue(new Error("denied"));

    await user.click(screen.getByRole("button", { name: "Şifreyi kopyala" }));

    expect(write).toHaveBeenCalledWith(password);
    await waitFor(() =>
      expect(toastError).toHaveBeenCalledWith("Kopyalanamadı. Şifreyi elle seçip kopyalayın."),
    );
    expect(screen.getByTestId("temporary-password")).toHaveTextContent(password ?? "");
    write.mockRestore();
    toastError.mockRestore();
  });

  it("keeps the password out of the client's memory even when the call fails", async () => {
    let sent = "";
    server.use(
      http.post(`${API}/workspaces/10/staff`, async ({ request }) => {
        sent = ((await request.json()) as { temporary_password: string }).temporary_password;
        return HttpResponse.json(fail("MAIL_NOT_CONFIGURED", "x"), { status: 409 });
      }),
    );
    const { client } = renderModal();
    const user = userEvent.setup();
    await user.type(screen.getByLabelText(/Kullanıcı adı/), "staff.new");
    await user.click(screen.getByRole("button", { name: "Hesabı aç" }));

    await screen.findByRole("alert");
    expect(sent).toHaveLength(16);
    expect(cacheDump(client)).not.toContain(sent);
    // The error object itself (what the mutation cache holds) carries no request body either.
    const errors = client
      .getMutationCache()
      .getAll()
      .map((m) => m.state.error);
    expect(
      JSON.stringify(errors, (_key, value) => (value instanceof Error ? { ...value } : value)),
    ).not.toContain(sent);
  });

  it("makes a new password for every account", async () => {
    const seen: string[] = [];
    server.use(
      http.post(`${API}/workspaces/10/staff`, async ({ request }) => {
        seen.push(((await request.json()) as { temporary_password: string }).temporary_password);
        return HttpResponse.json(ok(memberWire({ user_id: 9 })), { status: 201 });
      }),
    );
    for (const name of ["one.staff", "two.staff"]) {
      const user = userEvent.setup();
      const { unmount } = renderModal();
      await user.type(screen.getByLabelText(/Kullanıcı adı/), name);
      await user.click(screen.getByRole("button", { name: "Hesabı aç" }));
      await screen.findByTestId("temporary-password");
      unmount();
    }
    expect(seen).toHaveLength(2);
    expect(seen[0]).not.toBe(seen[1]);
  });

  it("sends the chosen project access of a plain member, and none for an admin", async () => {
    const bodies: Array<Record<string, unknown>> = [];
    server.use(
      http.post(`${API}/workspaces/10/staff`, async ({ request }) => {
        bodies.push((await request.json()) as Record<string, unknown>);
        return HttpResponse.json(ok(memberWire({ user_id: 9 })), { status: 201 });
      }),
    );
    const user = userEvent.setup();
    renderModal();
    await user.type(screen.getByLabelText(/Kullanıcı adı/), "staff.new");
    await user.selectOptions(screen.getByLabelText("API Service için erişim"), "EDITOR");
    await user.click(screen.getByRole("button", { name: "Hesabı aç" }));
    await screen.findByTestId("temporary-password");
    expect(bodies[0].project_roles).toEqual([{ project_id: 101, role: "EDITOR" }]);
  });

  it("disables the project choice for an admin and explains why", async () => {
    renderModal();
    const user = userEvent.setup();
    await user.selectOptions(screen.getByLabelText("Çalışma alanı rolü"), "ADMIN");

    expect(screen.queryByLabelText("API Service için erişim")).not.toBeInTheDocument();
    expect(screen.getByText(/Yöneticiler ve sahipler her projeye erişir/)).toBeInTheDocument();
  });

  it("validates the username before asking the server", async () => {
    let called = false;
    server.use(
      http.post(`${API}/workspaces/10/staff`, () => ((called = true), HttpResponse.json(ok({})))),
    );
    const user = userEvent.setup();
    renderModal();

    await user.click(screen.getByRole("button", { name: "Hesabı aç" }));
    expect(await screen.findByText("Kullanıcı adı gerekli.")).toBeInTheDocument();
    await user.type(screen.getByLabelText(/Kullanıcı adı/), "admin");
    await user.click(screen.getByRole("button", { name: "Hesabı aç" }));
    await screen.findByText(/3–50 karakter olmalı/);
    expect(called).toBe(false);
  });

  it("puts a taken username on the username field", async () => {
    server.use(
      http.post(`${API}/workspaces/10/staff`, () =>
        HttpResponse.json(fail("USERNAME_TAKEN", "Username taken"), { status: 409 }),
      ),
    );
    const user = userEvent.setup();
    renderModal();
    await user.type(screen.getByLabelText(/Kullanıcı adı/), "staff.new");
    await user.click(screen.getByRole("button", { name: "Hesabı aç" }));

    const field = screen.getByLabelText(/Kullanıcı adı/);
    await waitFor(() => expect(field).toHaveAttribute("aria-invalid", "true"));
    expect(screen.queryByText("Username taken")).not.toBeInTheDocument();
    expect(screen.queryByTestId("temporary-password")).not.toBeInTheDocument();
  });

  it("says in the dialog when the company workspace is required (and shows no password)", async () => {
    server.use(
      http.post(`${API}/workspaces/10/staff`, () =>
        HttpResponse.json(fail("COMPANY_WORKSPACE_REQUIRED", "Company only"), { status: 409 }),
      ),
    );
    const user = userEvent.setup();
    renderModal();
    await user.type(screen.getByLabelText(/Kullanıcı adı/), "staff.new");
    await user.click(screen.getByRole("button", { name: "Hesabı aç" }));

    const dialog = screen.getByRole("dialog");
    const alert = await within(dialog).findByRole("alert");
    expect(alert).toHaveTextContent("Personel hesabı yalnızca firma alanlarında açılır.");
    expect(alert).not.toHaveTextContent("Company only");
    expect(screen.queryByTestId("temporary-password")).not.toBeInTheDocument();
  });

  it("sends no project access for an admin, even after some was chosen as a member", async () => {
    const bodies: Array<Record<string, unknown>> = [];
    server.use(
      http.post(`${API}/workspaces/10/staff`, async ({ request }) => {
        bodies.push((await request.json()) as Record<string, unknown>);
        return HttpResponse.json(ok(memberWire({ user_id: 9 })), { status: 201 });
      }),
    );
    const user = userEvent.setup();
    renderModal();
    await user.type(screen.getByLabelText(/Kullanıcı adı/), "staff.admin");
    await user.selectOptions(screen.getByLabelText("API Service için erişim"), "EDITOR");
    await user.selectOptions(screen.getByLabelText("Çalışma alanı rolü"), "ADMIN");
    await user.click(screen.getByRole("button", { name: "Hesabı aç" }));

    await screen.findByTestId("temporary-password");
    expect(bodies[0].role).toBe("ADMIN");
    expect(bodies[0].project_roles).toEqual([]);
  });

  it("does not show the temporary password again after the dialog was closed and opened anew", async () => {
    server.use(
      http.post(`${API}/workspaces/10/staff`, () =>
        HttpResponse.json(ok(memberWire({ user_id: 9, username: "staff.new" })), { status: 201 }),
      ),
    );
    function Reopening() {
      const [open, setOpen] = useState(true);
      return (
        <>
          <button onClick={() => setOpen(true)}>Personel ekle</button>
          <CreateStaffModal workspace={workspace()} isOpen={open} onClose={() => setOpen(false)} />
        </>
      );
    }
    renderWithQuery(<Reopening />);
    const user = userEvent.setup();
    await user.type(screen.getByLabelText(/Kullanıcı adı/), "staff.new");
    await user.click(screen.getByRole("button", { name: "Hesabı aç" }));
    const password = (await screen.findByTestId("temporary-password")).textContent ?? "";
    expect(password).toHaveLength(16);

    await user.click(screen.getByRole("button", { name: "Şifreyi aldım, kapat" }));
    await waitFor(() => expect(screen.queryByRole("dialog")).not.toBeInTheDocument());
    await user.click(screen.getByRole("button", { name: "Personel ekle" }));

    // A fresh form, not the success screen of the earlier account.
    expect(await screen.findByRole("button", { name: "Hesabı aç" })).toBeInTheDocument();
    expect(screen.queryByTestId("temporary-password")).not.toBeInTheDocument();
    expect(document.body.textContent).not.toContain(password);
    expect(screen.getByLabelText(/Kullanıcı adı/)).toHaveValue("");
  });

  it("gives focus back to the button that opened it, although the username field took focus on its own", async () => {
    function Opener() {
      const [open, setOpen] = useState(false);
      return (
        <>
          <button onClick={() => setOpen(true)}>Personel ekle</button>
          <CreateStaffModal workspace={workspace()} isOpen={open} onClose={() => setOpen(false)} />
        </>
      );
    }
    renderWithQuery(<Opener />);
    const user = userEvent.setup();
    const opener = screen.getByRole("button", { name: "Personel ekle" });

    await user.click(opener);
    await waitFor(() => expect(screen.getByLabelText(/Kullanıcı adı/)).toHaveFocus());
    await user.click(screen.getByRole("button", { name: "Vazgeç" }));

    expect(opener).toHaveFocus();
  });

  it("leaves a project that was deleted meanwhile out of the request", async () => {
    const bodies: Array<Record<string, unknown>> = [];
    server.use(
      http.post(`${API}/workspaces/10/staff`, async ({ request }) => {
        bodies.push((await request.json()) as Record<string, unknown>);
        return HttpResponse.json(ok(memberWire({ user_id: 9 })), { status: 201 });
      }),
    );
    const { rerender } = renderWithQuery(
      <CreateStaffModal workspace={workspace()} isOpen onClose={vi.fn()} />,
    );
    const user = userEvent.setup();
    await user.type(screen.getByLabelText(/Kullanıcı adı/), "staff.new");
    await user.selectOptions(screen.getByLabelText("API Service için erişim"), "EDITOR");
    await user.selectOptions(screen.getByLabelText("Web App için erişim"), "VIEWER");

    // The workspace list reloaded: "Web App" is gone.
    rerender(
      <CreateStaffModal
        workspace={workspace({
          projects: [{ id: 101, slug: "api", name: "API Service", role: "ADMIN" }],
        })}
        isOpen
        onClose={vi.fn()}
      />,
    );
    expect(screen.queryByLabelText("Web App için erişim")).not.toBeInTheDocument();
    await user.click(screen.getByRole("button", { name: "Hesabı aç" }));

    await screen.findByTestId("temporary-password");
    expect(bodies[0].project_roles).toEqual([{ project_id: 101, role: "EDITOR" }]);
  });

  it("keeps the staff-create help button on both the form and the password step", async () => {
    server.use(
      http.post(`${API}/workspaces/10/staff`, () =>
        HttpResponse.json(ok(memberWire({ user_id: 9, username: "staff.new" })), { status: 201 }),
      ),
    );
    renderModal();
    const user = userEvent.setup();

    const helpLabel = `Yardım: ${MESSAGES.tr.help.topics["staff-create"].title}`;
    const dialog = screen.getByRole("dialog", { name: "Personel hesabı ekle" });
    const helpButton = within(dialog).getByRole("button", { name: helpLabel });
    expect(helpButton).toBeInTheDocument();

    await user.click(helpButton);
    const helpPanel = screen.getByRole("dialog", {
      name: MESSAGES.tr.help.topics["staff-create"].title,
    });
    expect(helpPanel).toBeInTheDocument();

    await user.type(within(dialog).getByRole("textbox", { name: /Kullanıcı adı/ }), "staff.new");
    await user.click(screen.getByRole("button", { name: "Hesabı aç" }));
    await screen.findByTestId("temporary-password");

    const readyDialog = screen.getByRole("dialog", { name: "staff.new için hesap hazır" });
    expect(within(readyDialog).getByRole("button", { name: helpLabel })).toBeInTheDocument();
    expect(
      screen.getByRole("dialog", { name: MESSAGES.tr.help.topics["staff-create"].title }),
    ).toBe(helpPanel);
  });
});
