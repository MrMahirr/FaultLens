import { screen, waitFor } from "@/test/rtl";
import userEvent from "@testing-library/user-event";
import { http, HttpResponse } from "msw";
import toast from "react-hot-toast";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { useAuthStore } from "@/features/auth/store/auth.store";
import { API, fail, ok, server } from "@/test/msw/server";
import { renderWithQuery } from "@/test/utils";
import { AccountPasswordCard } from "./AccountPasswordCard";
import { profileProp } from "./accountTestUtils";

function renderCard(hasPassword: boolean) {
  return renderWithQuery(
    <AccountPasswordCard
      profile={profileProp({ hasPassword })}
      fallbackUsername="ayse"
      isLoading={false}
    />,
  );
}

const setupButton = () => screen.getByRole("button", { name: "Şifre belirle" });

describe("AccountPasswordCard", () => {
  beforeEach(() => {
    useAuthStore.setState({ token: "t", user: { username: "ayse", role: "VIEWER" } });
    vi.spyOn(toast, "success").mockImplementation(() => "");
    vi.spyOn(toast, "error").mockImplementation(() => "");
  });

  it("shows the change-password form for an account with a password", () => {
    renderCard(true);

    expect(screen.getByLabelText(/Mevcut şifre/)).toBeInTheDocument();
    expect(screen.queryByRole("button", { name: "Şifre belirle" })).toBeNull();
  });

  it("offers a set-password e-mail to a passwordless account and confirms it was sent", async () => {
    let called = 0;
    server.use(
      http.post(`${API}/auth/password/setup`, () => {
        called += 1;
        return HttpResponse.json(ok({ status: "SETUP_SENT" }), { status: 202 });
      }),
    );
    renderCard(false);

    expect(screen.queryByLabelText(/Mevcut şifre/)).toBeNull();
    await userEvent.setup().click(setupButton());

    expect(await screen.findByText(/şifre belirleme bağlantısı gönderildi/)).toBeVisible();
    expect(called).toBe(1);
  });

  it("explains that a password is already set (409) and refreshes the profile", async () => {
    server.use(
      http.post(`${API}/auth/password/setup`, () =>
        HttpResponse.json(fail("PASSWORD_ALREADY_SET", "set"), { status: 409 }),
      ),
      http.get(`${API}/auth/profile`, () =>
        HttpResponse.json(
          ok({
            username: "ayse",
            email: "a@b.c",
            role: "VIEWER",
            email_verified: true,
            has_password: true,
          }),
        ),
      ),
    );
    renderCard(false);

    await userEvent.setup().click(setupButton());

    expect(await screen.findByRole("alert")).toHaveTextContent(
      "Bu hesapta zaten bir şifre tanımlı.",
    );
  });

  it("shows the Retry-After seconds on 429", async () => {
    server.use(
      http.post(`${API}/auth/password/setup`, () =>
        HttpResponse.json(fail("RATE_LIMITED", "slow"), {
          status: 429,
          headers: { "Retry-After": "120" },
        }),
      ),
    );
    renderCard(false);

    await userEvent.setup().click(setupButton());

    expect(await screen.findByRole("alert")).toHaveTextContent(
      "Çok fazla deneme yapıldı. 120 sn sonra tekrar deneyin.",
    );
    expect(useAuthStore.getState().token).toBe("t");
  });

  it("falls back to a generic 429 message without Retry-After", async () => {
    server.use(
      http.post(`${API}/auth/password/setup`, () =>
        HttpResponse.json(fail("RATE_LIMITED", "slow"), { status: 429 }),
      ),
    );
    renderCard(false);

    await userEvent.setup().click(setupButton());

    await waitFor(() =>
      expect(screen.getByRole("alert")).toHaveTextContent(
        "Çok fazla deneme yapıldı. Lütfen daha sonra",
      ),
    );
  });
});
