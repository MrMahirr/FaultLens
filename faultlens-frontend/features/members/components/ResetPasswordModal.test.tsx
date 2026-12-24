import userEvent from "@testing-library/user-event";
import { http, HttpResponse } from "msw";
import { useState } from "react";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { screen, waitFor } from "@/test/rtl";
import { API, fail, ok, server } from "@/test/msw/server";
import { createTestQueryClient, renderWithQuery } from "@/test/utils";
import { member, memberWire, signInAccount } from "../testing/fixtures";
import { ResetPasswordModal } from "./ResetPasswordModal";

describe("ResetPasswordModal", () => {
  beforeEach(() => signInAccount(1, "alice"));
  const staff = member({ userId: 4, username: "staff.one", managed: true });

  it("resets with a browser-made password and shows it once, not in the client's memory", async () => {
    let sent = "";
    server.use(
      http.post(`${API}/workspaces/10/members/4/reset-password`, async ({ request }) => {
        sent = ((await request.json()) as { temporary_password: string }).temporary_password;
        return HttpResponse.json(ok(memberWire({ user_id: 4 })));
      }),
    );
    const client = createTestQueryClient();
    const onClose = vi.fn();
    renderWithQuery(
      <ResetPasswordModal workspaceId={10} member={staff} onClose={onClose} />,
      client,
    );
    const user = userEvent.setup();

    await user.click(screen.getByRole("button", { name: "Şifreyi sıfırla" }));
    const shown = await screen.findByTestId("temporary-password");

    expect(shown.textContent).toBe(sent);
    expect(sent).toHaveLength(16);
    expect(
      JSON.stringify(
        client
          .getMutationCache()
          .getAll()
          .map((m) => m.state),
      ),
    ).not.toContain(sent);
    await user.click(screen.getByRole("button", { name: "Şifreyi aldım, kapat" }));
    expect(onClose).toHaveBeenCalled();
  });

  it("keeps the new password on screen: Esc does nothing, the dialog has a name", async () => {
    server.use(
      http.post(`${API}/workspaces/10/members/4/reset-password`, () =>
        HttpResponse.json(ok(memberWire({ user_id: 4 }))),
      ),
    );
    const onClose = vi.fn();
    renderWithQuery(<ResetPasswordModal workspaceId={10} member={staff} onClose={onClose} />);
    const user = userEvent.setup();

    await user.click(screen.getByRole("button", { name: "Şifreyi sıfırla" }));
    await screen.findByTestId("temporary-password");
    expect(
      screen.getByRole("dialog", { name: "staff.one için yeni şifre hazır" }),
    ).toBeInTheDocument();
    await user.keyboard("{Escape}");
    expect(onClose).not.toHaveBeenCalled();
    expect(screen.getByTestId("temporary-password")).toBeInTheDocument();
  });

  it("says NOT_MANAGED in words and shows no password", async () => {
    server.use(
      http.post(`${API}/workspaces/10/members/4/reset-password`, () =>
        HttpResponse.json(fail("NOT_MANAGED", "Not managed"), { status: 409 }),
      ),
    );
    renderWithQuery(<ResetPasswordModal workspaceId={10} member={staff} onClose={vi.fn()} />);

    await userEvent.setup().click(screen.getByRole("button", { name: "Şifreyi sıfırla" }));
    const alert = await screen.findByRole("alert");
    expect(alert).toHaveTextContent(
      "Şifreyi yalnızca çalışma alanının açtığı personel hesapları için sıfırlayabilirsiniz.",
    );
    expect(alert).not.toHaveTextContent("Not managed");
    expect(screen.queryByTestId("temporary-password")).not.toBeInTheDocument();
  });

  it("stays closed without a member", () => {
    renderWithQuery(<ResetPasswordModal workspaceId={10} member={null} onClose={vi.fn()} />);
    expect(screen.queryByRole("dialog")).not.toBeInTheDocument();
  });

  it("does not show the new password again after the dialog was closed and opened anew", async () => {
    server.use(
      http.post(`${API}/workspaces/10/members/4/reset-password`, () =>
        HttpResponse.json(ok(memberWire({ user_id: 4 }))),
      ),
    );
    function Reopening() {
      const [target, setTarget] = useState<typeof staff | null>(staff);
      return (
        <>
          <button onClick={() => setTarget(staff)}>Yeniden aç</button>
          <ResetPasswordModal workspaceId={10} member={target} onClose={() => setTarget(null)} />
        </>
      );
    }
    renderWithQuery(<Reopening />);
    const user = userEvent.setup();

    await user.click(screen.getByRole("button", { name: "Şifreyi sıfırla" }));
    const password = (await screen.findByTestId("temporary-password")).textContent ?? "";
    expect(password).toHaveLength(16);

    await user.click(screen.getByRole("button", { name: "Şifreyi aldım, kapat" }));
    await waitFor(() => expect(screen.queryByRole("dialog")).not.toBeInTheDocument());
    await user.click(screen.getByRole("button", { name: "Yeniden aç" }));

    // The question again, not the password of the earlier reset.
    expect(await screen.findByRole("button", { name: "Şifreyi sıfırla" })).toBeInTheDocument();
    expect(screen.queryByTestId("temporary-password")).not.toBeInTheDocument();
    expect(document.body.textContent).not.toContain(password);
  });
});
