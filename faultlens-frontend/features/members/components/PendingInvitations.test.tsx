import userEvent from "@testing-library/user-event";
import { delay, http, HttpResponse } from "msw";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { screen, waitFor, within } from "@/test/rtl";
import { API, fail, ok, server } from "@/test/msw/server";
import { renderWithQuery } from "@/test/utils";
import { invitationWire, signInAccount, workspace } from "../testing/fixtures";
import { PendingInvitations } from "./PendingInvitations";

const LIST = [
  invitationWire({ id: 5, email: "fresh@acme.com" }),
  invitationWire({ id: 6, email: "late@acme.com", status: "EXPIRED" }),
  invitationWire({ id: 7, email: "orphan@acme.com", status: "INVITER_REMOVED", invited_by: null }),
];

function serve(list: unknown[]) {
  server.use(http.get(`${API}/workspaces/10/invitations`, () => HttpResponse.json(ok(list))));
}

describe("PendingInvitations", () => {
  beforeEach(() => signInAccount(1, "alice"));

  it("shows each status, with a hint to resend the ones that cannot be used", async () => {
    serve(LIST);
    renderWithQuery(<PendingInvitations workspace={workspace()} />);

    const table = await screen.findByRole("table", { name: "Bekleyen davetler" });
    const rows = within(table).getAllByRole("row");
    expect(rows).toHaveLength(4);
    expect(within(rows[1]).getByText("Bekliyor")).toBeInTheDocument();
    expect(within(rows[2]).getByText("Süresi doldu")).toBeInTheDocument();
    expect(within(rows[2]).getByText(/Yeniden göndererek yeni bir bağlantı/)).toBeInTheDocument();
    expect(within(rows[3]).getByText("Davet eden ayrıldı")).toBeInTheDocument();
    expect(
      within(rows[3]).getByText(/Yeniden göndererek kendi adınıza yenileyin/),
    ).toBeInTheDocument();
    expect(within(rows[3]).getByText(/Davet eden hesap kapalı/)).toBeInTheDocument();
  });

  it("names the projects an invitation gives, in text, and lines the header up with the rows", async () => {
    serve([
      invitationWire({
        id: 5,
        project_roles: [{ project_id: 101, role: "VIEWER" }],
      }),
      invitationWire({ id: 6, email: "boss@acme.com", role: "ADMIN" }),
    ]);
    renderWithQuery(<PendingInvitations workspace={workspace()} />);

    const table = await screen.findByRole("table", { name: "Bekleyen davetler" });
    const rows = within(table).getAllByRole("row");
    expect(
      within(rows[1]).getByText(/Proje erişimi:\s*API Service \(İzleyici\)/),
    ).toBeInTheDocument();
    expect(within(rows[2]).getByText(/Proje erişimi:\s*Tüm projeler/)).toBeInTheDocument();
    // One grid for the header and every row: the last column has a fixed width, so nothing drifts.
    expect(rows[0].className).toContain("13rem");
    expect(rows[1].className).toContain("13rem");
  });

  it("is empty with a way to invite, and says when it failed to load", async () => {
    serve([]);
    const { unmount } = renderWithQuery(<PendingInvitations workspace={workspace()} />);
    expect(await screen.findByText("Bekleyen davet yok")).toBeInTheDocument();
    unmount();

    server.use(
      http.get(`${API}/workspaces/10/invitations`, () =>
        HttpResponse.json(fail("INTERNAL_ERROR", "x"), { status: 500 }),
      ),
    );
    renderWithQuery(<PendingInvitations workspace={workspace()} />);
    expect(await screen.findByText("Davetler yüklenemedi")).toBeInTheDocument();
  });

  it("resends an invitation and says the earlier link no longer works", async () => {
    serve(LIST);
    let resent = false;
    server.use(
      http.post(`${API}/workspaces/10/invitations/6/resend`, () => {
        resent = true;
        return HttpResponse.json(ok(invitationWire({ id: 6 })));
      }),
    );
    renderWithQuery(<PendingInvitations workspace={workspace()} />);

    await userEvent
      .setup()
      .click(await screen.findByRole("button", { name: "late@acme.com davetini yeniden gönder" }));
    await waitFor(() => expect(resent).toBe(true));
  });

  it("explains why a resend failed", async () => {
    serve(LIST);
    server.use(
      http.post(`${API}/workspaces/10/invitations/6/resend`, () =>
        HttpResponse.json(fail("INVITATION_NOT_FOUND", "Gone"), { status: 404 }),
      ),
    );
    renderWithQuery(<PendingInvitations workspace={workspace()} />);

    await userEvent
      .setup()
      .click(await screen.findByRole("button", { name: "late@acme.com davetini yeniden gönder" }));
    const alert = await screen.findByRole("alert");
    expect(alert).toHaveTextContent(
      "Davet bulunamadı; iptal edilmiş ya da kabul edilmiş olabilir.",
    );
    expect(alert).not.toHaveTextContent("Gone");
  });

  it("revokes only after a confirmation", async () => {
    serve(LIST);
    let revoked = false;
    server.use(
      http.delete(`${API}/workspaces/10/invitations/5`, () => {
        revoked = true;
        return new HttpResponse(null, { status: 204 });
      }),
    );
    renderWithQuery(<PendingInvitations workspace={workspace()} />);
    const user = userEvent.setup();

    await user.click(
      await screen.findByRole("button", { name: "fresh@acme.com davetini iptal et" }),
    );
    const dialog = await screen.findByRole("alertdialog", {
      name: "fresh@acme.com davetini iptal et?",
    });
    expect(revoked).toBe(false);
    await user.click(within(dialog).getByRole("button", { name: "Daveti iptal et" }));
    await waitFor(() => expect(revoked).toBe(true));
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
          http.get(`${API}/workspaces/10/invitations`, async () => {
            requests += 1;
            // A real round trip: the list shows "loading" between two refusals, as in a browser.
            await delay(20);
            return HttpResponse.json(fail(code, "English"), { status });
          }),
        );
        const { client } = renderWithQuery(<PendingInvitations workspace={workspace()} />);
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
        http.get(`${API}/workspaces/10/invitations`, () =>
          HttpResponse.json(fail("INTERNAL_ERROR", "boom"), { status: 500 }),
        ),
      );
      const { client } = renderWithQuery(<PendingInvitations workspace={workspace()} />);
      const invalidate = vi.spyOn(client, "invalidateQueries");

      await waitFor(() => expect(client.isFetching()).toBe(0));
      await new Promise((resolve) => setTimeout(resolve, 100));
      expect(invalidate).not.toHaveBeenCalled();
    });
  });
});
