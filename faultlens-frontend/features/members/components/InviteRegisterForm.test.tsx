import userEvent from "@testing-library/user-event";
import { http, HttpResponse } from "msw";
import { describe, expect, it, vi } from "vitest";
import { screen, waitFor } from "@/test/rtl";
import { API, ok, server } from "@/test/msw/server";
import { renderWithQuery } from "@/test/utils";
import { accountToken, signInAccount } from "../testing/fixtures";
import { InviteRegisterForm } from "./InviteRegisterForm";

describe("InviteRegisterForm", () => {
  it("sends the registration without an Authorization header, even when an access token exists", async () => {
    let authorization: string | null = "not called";
    server.use(
      http.post(`${API}/invitations/register`, ({ request }) => {
        authorization = request.headers.get("authorization");
        return HttpResponse.json(
          ok({ token: accountToken(9, "newbie"), expires_at: "x", must_change_password: false }),
          { status: 201 },
        );
      }),
    );
    // Somebody else's session is in memory (a must-change-password one would be refused everywhere).
    signInAccount(5, "ayse", true);
    const onRegistered = vi.fn();
    renderWithQuery(
      <InviteRegisterForm
        token="invite-token"
        emailMasked="n***@acme.com"
        onRegistered={onRegistered}
        onFailed={() => false}
      />,
    );
    const user = userEvent.setup();

    await user.type(screen.getByLabelText(/Kullanıcı adı/), "newbie");
    await user.type(screen.getByLabelText("Şifre"), "Str0ng!Passw0rd");
    await user.type(screen.getByLabelText("Şifre (tekrar)"), "Str0ng!Passw0rd");
    await user.click(screen.getByRole("button", { name: "Hesap oluştur ve katıl" }));

    await waitFor(() => expect(onRegistered).toHaveBeenCalled());
    expect(authorization).toBeNull();
  });
});
