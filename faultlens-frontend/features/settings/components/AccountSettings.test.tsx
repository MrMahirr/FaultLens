import { screen, waitFor, within } from "@/test/rtl";
import userEvent from "@testing-library/user-event";
import { http, HttpResponse } from "msw";
import toast from "react-hot-toast";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { useAuthStore } from "@/features/auth/store/auth.store";
import { API, fail, ok, server } from "@/test/msw/server";
import { renderWithQuery } from "@/test/utils";
import { AccountSettings } from "./AccountSettings";

function profile(emailVerified: boolean, email: string | null = "ayse@example.com") {
  return http.get(`${API}/auth/profile`, () =>
    HttpResponse.json(
      ok({ username: "ayse", email, role: "VIEWER", email_verified: emailVerified }),
    ),
  );
}

/** The personal-details form (the security form below it also has a "Mevcut şifre" field). */
const profileForm = () => screen.getByRole("form", { name: "Kişisel bilgiler" });

describe("AccountSettings e-mail verification and change", () => {
  beforeEach(() => {
    useAuthStore.setState({ token: "t", user: { username: "ayse", role: "VIEWER" } });
    vi.spyOn(toast, "success").mockImplementation(() => "");
    vi.spyOn(toast, "error").mockImplementation(() => "");
  });

  it("shows a verified address without a send button", async () => {
    server.use(profile(true));
    renderWithQuery(<AccountSettings />);

    expect(await screen.findByText("Doğrulanmış")).toBeInTheDocument();
    expect(screen.queryByRole("button", { name: "Doğrulama e-postası gönder" })).toBeNull();
  });

  it("sends a verification e-mail for an unverified address", async () => {
    let sent = 0;
    server.use(
      profile(false),
      http.post(`${API}/auth/email/verification`, () => {
        sent += 1;
        return HttpResponse.json(ok({ status: "CONFIRMATION_SENT" }), { status: 202 });
      }),
    );
    renderWithQuery(<AccountSettings />);

    expect(await screen.findByText("Doğrulanmamış")).toBeInTheDocument();
    await userEvent
      .setup()
      .click(screen.getByRole("button", { name: "Doğrulama e-postası gönder" }));

    await waitFor(() => expect(sent).toBe(1));
    expect(toast.success).toHaveBeenCalledWith(
      expect.stringContaining("Doğrulama e-postası gönderildi"),
    );
  });

  it("explains when sending is rate limited", async () => {
    server.use(
      profile(false),
      http.post(`${API}/auth/email/verification`, () =>
        HttpResponse.json(fail("RATE_LIMITED", "slow down"), { status: 429 }),
      ),
    );
    renderWithQuery(<AccountSettings />);

    await userEvent
      .setup()
      .click(await screen.findByRole("button", { name: "Doğrulama e-postası gönder" }));

    await waitFor(() =>
      expect(toast.error).toHaveBeenCalledWith(expect.stringContaining("Çok fazla doğrulama")),
    );
  });

  it("asks for the current password only when the e-mail changes and sends it", async () => {
    let body: unknown;
    server.use(
      profile(true),
      http.put(`${API}/auth/profile`, async ({ request }) => {
        body = await request.json();
        return HttpResponse.json(
          ok({
            username: "ayse",
            email: "new@example.com",
            role: "VIEWER",
            email_verified: false,
            token: "fresh",
            expires_at: "2026-12-16T00:00:00Z",
          }),
        );
      }),
    );
    const user = userEvent.setup();
    renderWithQuery(<AccountSettings />);

    const email = await screen.findByLabelText("E-posta adresi");
    expect(within(profileForm()).queryByLabelText(/Mevcut şifre/)).toBeNull();

    await user.clear(email);
    await user.type(email, "new@example.com");
    const save = screen.getByRole("button", { name: "Bilgileri kaydet" });
    expect(save).toBeDisabled();

    await user.type(within(profileForm()).getByLabelText(/Mevcut şifre/), "Old-Pass-1!");
    await user.click(save);

    await waitFor(() =>
      expect(body).toEqual({
        username: "ayse",
        email: "new@example.com",
        current_password: "Old-Pass-1!",
      }),
    );
    expect(await screen.findByText("Doğrulanmamış")).toBeInTheDocument();
    expect(within(profileForm()).queryByLabelText(/Mevcut şifre/)).toBeNull();
  });
});
