import userEvent from "@testing-library/user-event";
import { http, HttpResponse } from "msw";
import { useState } from "react";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { screen, waitFor } from "@/test/rtl";
import { API, fail, ok, server } from "@/test/msw/server";
import { renderWithQuery } from "@/test/utils";
import { invitationWire, signInAccount, workspace } from "../testing/fixtures";
import { InviteModal } from "./InviteModal";

describe("InviteModal", () => {
  beforeEach(() => signInAccount(1, "alice"));

  it("sends the address, role, access and mail language, then closes", async () => {
    let body: Record<string, unknown> = {};
    server.use(
      http.post(`${API}/workspaces/10/invitations`, async ({ request }) => {
        body = (await request.json()) as Record<string, unknown>;
        return HttpResponse.json(ok(invitationWire()), { status: 201 });
      }),
    );
    const onClose = vi.fn();
    renderWithQuery(<InviteModal workspace={workspace()} isOpen onClose={onClose} />);
    const user = userEvent.setup();

    await user.type(screen.getByLabelText(/E-posta adresi/), "new@acme.com");
    await user.selectOptions(screen.getByLabelText("Web App için erişim"), "VIEWER");
    await user.selectOptions(screen.getByLabelText("E-posta dili"), "en");
    await user.click(screen.getByRole("button", { name: "Daveti gönder" }));

    await waitFor(() => expect(onClose).toHaveBeenCalled());
    expect(body).toEqual({
      email: "new@acme.com",
      role: "MEMBER",
      project_roles: [{ project_id: 102, role: "VIEWER" }],
      locale: "en",
    });
  });

  it("is called the shared invitation in a personal workspace", () => {
    renderWithQuery(
      <InviteModal workspace={workspace({ type: "PERSONAL" })} isOpen onClose={vi.fn()} />,
    );
    expect(screen.getByRole("dialog", { name: "Ortak davet et" })).toBeInTheDocument();
  });

  it("checks the address before asking the server", async () => {
    let called = false;
    server.use(
      http.post(
        `${API}/workspaces/10/invitations`,
        () => ((called = true), HttpResponse.json(ok({}))),
      ),
    );
    renderWithQuery(<InviteModal workspace={workspace()} isOpen onClose={vi.fn()} />);
    const user = userEvent.setup();

    await user.click(screen.getByRole("button", { name: "Daveti gönder" }));
    expect(await screen.findByText("E-posta adresi gerekli.")).toBeInTheDocument();
    await user.type(screen.getByLabelText(/E-posta adresi/), "not-an-address");
    await user.click(screen.getByRole("button", { name: "Daveti gönder" }));
    expect(await screen.findByText("Geçerli bir e-posta adresi girin.")).toBeInTheDocument();
    expect(called).toBe(false);
  });

  it.each([
    ["INVITATION_EXISTS", "Bu adrese zaten bekleyen bir davet var."],
    ["ALREADY_MEMBER", "Bu kişi zaten çalışma alanının üyesi."],
  ])("ties %s to the address field, in our own words", async (code, text) => {
    server.use(
      http.post(`${API}/workspaces/10/invitations`, () =>
        HttpResponse.json(fail(code, "English server text"), { status: 409 }),
      ),
    );
    renderWithQuery(<InviteModal workspace={workspace()} isOpen onClose={vi.fn()} />);
    const user = userEvent.setup();

    await user.type(screen.getByLabelText(/E-posta adresi/), "new@acme.com");
    await user.click(screen.getByRole("button", { name: "Daveti gönder" }));

    const field = screen.getByLabelText(/E-posta adresi/);
    await waitFor(() => expect(field).toHaveAttribute("aria-invalid", "true"));
    expect(field).toHaveAccessibleDescription(expect.stringContaining(text));
    expect(field).toHaveFocus();
  });

  it.each([
    ["MAIL_NOT_CONFIGURED", /e-posta sunucusu ayarlı değil/i],
    ["QUOTA_EXCEEDED", /üye limitine ulaştı; bekleyen davetler de sayılır/],
  ])("explains %s in our own words and keeps the dialog open", async (code, text) => {
    server.use(
      http.post(`${API}/workspaces/10/invitations`, () =>
        HttpResponse.json(fail(code, "English server text"), { status: 409 }),
      ),
    );
    const onClose = vi.fn();
    renderWithQuery(<InviteModal workspace={workspace()} isOpen onClose={onClose} />);
    const user = userEvent.setup();

    await user.type(screen.getByLabelText(/E-posta adresi/), "new@acme.com");
    await user.click(screen.getByRole("button", { name: "Daveti gönder" }));

    const alert = await screen.findByRole("alert");
    expect(alert).toHaveTextContent(text);
    expect(alert).not.toHaveTextContent("English server text");
    expect(onClose).not.toHaveBeenCalled();
  });

  it("offers a retry on a concurrent change", async () => {
    let calls = 0;
    server.use(
      http.post(`${API}/workspaces/10/invitations`, () => {
        calls += 1;
        return calls === 1
          ? HttpResponse.json(fail("CONCURRENT_CHANGE", "x"), { status: 409 })
          : HttpResponse.json(ok(invitationWire()), { status: 201 });
      }),
    );
    const onClose = vi.fn();
    renderWithQuery(<InviteModal workspace={workspace()} isOpen onClose={onClose} />);
    const user = userEvent.setup();

    await user.type(screen.getByLabelText(/E-posta adresi/), "new@acme.com");
    await user.click(screen.getByRole("button", { name: "Daveti gönder" }));
    await user.click(await screen.findByRole("button", { name: "Tekrar deneyin" }));
    await waitFor(() => expect(onClose).toHaveBeenCalled());
    expect(calls).toBe(2);
  });

  it("sends no project access for an admin, even after some was chosen as a member", async () => {
    let body: Record<string, unknown> = {};
    server.use(
      http.post(`${API}/workspaces/10/invitations`, async ({ request }) => {
        body = (await request.json()) as Record<string, unknown>;
        return HttpResponse.json(ok(invitationWire({ role: "ADMIN" })), { status: 201 });
      }),
    );
    const onClose = vi.fn();
    renderWithQuery(<InviteModal workspace={workspace()} isOpen onClose={onClose} />);
    const user = userEvent.setup();

    await user.type(screen.getByLabelText(/E-posta adresi/), "boss@acme.com");
    await user.selectOptions(screen.getByLabelText("API Service için erişim"), "EDITOR");
    await user.selectOptions(screen.getByLabelText("Çalışma alanı rolü"), "ADMIN");
    await user.click(screen.getByRole("button", { name: "Daveti gönder" }));

    await waitFor(() => expect(onClose).toHaveBeenCalled());
    expect(body.role).toBe("ADMIN");
    expect(body.project_roles).toEqual([]);
  });

  it("leaves a project that was deleted meanwhile out of the request", async () => {
    let body: Record<string, unknown> = {};
    server.use(
      http.post(`${API}/workspaces/10/invitations`, async ({ request }) => {
        body = (await request.json()) as Record<string, unknown>;
        return HttpResponse.json(ok(invitationWire()), { status: 201 });
      }),
    );
    const onClose = vi.fn();
    const { rerender } = renderWithQuery(
      <InviteModal workspace={workspace()} isOpen onClose={onClose} />,
    );
    const user = userEvent.setup();
    await user.type(screen.getByLabelText(/E-posta adresi/), "new@acme.com");
    await user.selectOptions(screen.getByLabelText("API Service için erişim"), "EDITOR");
    await user.selectOptions(screen.getByLabelText("Web App için erişim"), "VIEWER");

    rerender(
      <InviteModal
        workspace={workspace({
          projects: [{ id: 101, slug: "api", name: "API Service", role: "ADMIN" }],
        })}
        isOpen
        onClose={onClose}
      />,
    );
    await user.click(screen.getByRole("button", { name: "Daveti gönder" }));

    await waitFor(() => expect(onClose).toHaveBeenCalled());
    expect(body.project_roles).toEqual([{ project_id: 101, role: "EDITOR" }]);
  });

  it("gives focus back to the button that opened it, although the address field took focus on its own", async () => {
    function Opener() {
      const [open, setOpen] = useState(false);
      return (
        <>
          <button onClick={() => setOpen(true)}>Davet et</button>
          <InviteModal workspace={workspace()} isOpen={open} onClose={() => setOpen(false)} />
        </>
      );
    }
    renderWithQuery(<Opener />);
    const user = userEvent.setup();
    const opener = screen.getByRole("button", { name: "Davet et" });

    await user.click(opener);
    await waitFor(() => expect(screen.getByLabelText(/E-posta adresi/)).toHaveFocus());
    await user.click(screen.getByRole("button", { name: "Vazgeç" }));

    expect(opener).toHaveFocus();
  });

  it("tells a deleted project in words that need no closing and reopening", async () => {
    server.use(
      http.post(`${API}/workspaces/10/invitations`, () =>
        HttpResponse.json(fail("PROJECT_NOT_FOUND", "English"), { status: 404 }),
      ),
    );
    renderWithQuery(<InviteModal workspace={workspace()} isOpen onClose={vi.fn()} />);
    const user = userEvent.setup();

    await user.type(screen.getByLabelText(/E-posta adresi/), "new@acme.com");
    await user.click(screen.getByRole("button", { name: "Daveti gönder" }));

    const alert = await screen.findByRole("alert");
    expect(alert).toHaveTextContent(
      "Proje listesi yenilendi; seçimi kontrol edip yeniden deneyin.",
    );
    expect(alert).not.toHaveTextContent(/kapatıp/);
  });
});
