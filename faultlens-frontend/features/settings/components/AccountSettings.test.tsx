import { screen, waitFor, within } from "@/test/rtl";
import userEvent from "@testing-library/user-event";
import { http, HttpResponse } from "msw";
import toast from "react-hot-toast";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { useAuthStore } from "@/features/auth/store/auth.store";
import { API, fail, ok, server } from "@/test/msw/server";
import { renderWithQuery } from "@/test/utils";
import { AccountSettings } from "./AccountSettings";
import {
  authConfigHandler,
  identitiesHandler,
  profileHandler,
  profileWire,
} from "./accountTestUtils";

const refresh = vi.fn();

vi.mock("next/navigation", () => ({
  useRouter: () => ({ refresh, push: vi.fn(), replace: vi.fn() }),
  useSearchParams: () => new URLSearchParams(window.location.search),
}));

/** The personal-details form (the security form below it also has a "Mevcut şifre" field). */
const profileForm = () => screen.getByRole("form", { name: "Kişisel bilgiler" });

function useDefaults(profile: Record<string, unknown> = {}) {
  server.use(profileHandler(profile), identitiesHandler(), authConfigHandler(false));
}

describe("AccountSettings e-mail verification and change", () => {
  beforeEach(() => {
    useAuthStore.setState({ token: "t", user: { username: "ayse", role: "VIEWER" } });
    vi.spyOn(toast, "success").mockImplementation(() => "");
    vi.spyOn(toast, "error").mockImplementation(() => "");
  });

  it("shows a verified address without a send button", async () => {
    useDefaults();
    renderWithQuery(<AccountSettings />);

    expect(await screen.findByText("Doğrulanmış")).toBeInTheDocument();
    expect(screen.queryByRole("button", { name: "Doğrulama e-postası gönder" })).toBeNull();
  });

  it("sends a verification e-mail for an unverified address", async () => {
    let sent = 0;
    useDefaults({ email_verified: false });
    server.use(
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
    useDefaults({ email_verified: false });
    server.use(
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

  it("asks for the current password only when the e-mail changes, sends it and shows the pending state", async () => {
    let body: unknown;
    useDefaults();
    server.use(
      http.put(`${API}/auth/profile`, async ({ request }) => {
        body = await request.json();
        return HttpResponse.json(
          ok({
            ...profileWire({ email_pending: "new@example.com" }),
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
        email: "new@example.com",
        current_password: "Old-Pass-1!",
      }),
    );
    // The old address stays in force until the new one is confirmed.
    expect(
      await screen.findByText(
        "new@example.com adresine doğrulama bağlantısı gönderildi; doğrulanana kadar mevcut adresiniz geçerlidir.",
      ),
    ).toBeInTheDocument();
    expect(within(profileForm()).queryByLabelText(/Mevcut şifre/)).toBeNull();
  });

  it("cancels a pending e-mail change", async () => {
    let cancelled = false;
    server.use(
      http.get(`${API}/auth/profile`, () =>
        HttpResponse.json(ok(profileWire({ email_pending: cancelled ? null : "new@example.com" }))),
      ),
      http.delete(`${API}/auth/email/pending`, () => {
        cancelled = true;
        return new HttpResponse(null, { status: 204 });
      }),
      identitiesHandler(),
      authConfigHandler(false),
    );
    renderWithQuery(<AccountSettings />);

    const user = userEvent.setup();
    expect(
      await screen.findByText(/new@example.com adresine doğrulama bağlantısı/),
    ).toBeInTheDocument();
    await user.click(screen.getByRole("button", { name: "İptal" }));

    await waitFor(() =>
      expect(screen.queryByText(/doğrulanana kadar mevcut adresiniz/)).toBeNull(),
    );
    expect(toast.success).toHaveBeenCalledWith("Bekleyen e-posta değişikliği iptal edildi.");
  });

  it("disables the e-mail change for a passwordless account and points to setting a password", async () => {
    useDefaults({ has_password: false });
    renderWithQuery(<AccountSettings />);

    const email = await screen.findByLabelText("E-posta adresi");
    expect(email).toBeDisabled();
    expect(within(profileForm()).getByRole("link", { name: "Şifre belirle" })).toHaveAttribute(
      "href",
      "#account-password",
    );
  });

  it("explains a rate limited e-mail change with the Retry-After seconds", async () => {
    useDefaults();
    server.use(
      http.put(`${API}/auth/profile`, () =>
        HttpResponse.json(fail("RATE_LIMITED", "slow down"), {
          status: 429,
          headers: { "Retry-After": "90" },
        }),
      ),
    );
    const user = userEvent.setup();
    renderWithQuery(<AccountSettings />);

    const email = await screen.findByLabelText("E-posta adresi");
    await user.clear(email);
    await user.type(email, "new@example.com");
    await user.type(within(profileForm()).getByLabelText(/Mevcut şifre/), "Old-Pass-1!");
    await user.click(screen.getByRole("button", { name: "Bilgileri kaydet" }));

    expect(await within(profileForm()).findByRole("alert")).toHaveTextContent(
      "Çok fazla e-posta değişikliği denemesi yapıldı. 90 sn sonra tekrar deneyin.",
    );
    expect(within(profileForm()).getAllByRole("alert")).toHaveLength(1);
    expect(toast.error).not.toHaveBeenCalled();
  });

  it("shows the current password as a field error when it is wrong without duplicating banner or toast", async () => {
    useDefaults();
    server.use(
      http.put(`${API}/auth/profile`, () =>
        HttpResponse.json(fail("INVALID_CURRENT_PASSWORD", "wrong"), { status: 400 }),
      ),
    );
    const user = userEvent.setup();
    renderWithQuery(<AccountSettings />);

    const email = await screen.findByLabelText("E-posta adresi");
    await user.clear(email);
    await user.type(email, "new@example.com");
    await user.type(within(profileForm()).getByLabelText(/Mevcut şifre/), "nope");
    await user.click(screen.getByRole("button", { name: "Bilgileri kaydet" }));

    expect(await within(profileForm()).findByText("Mevcut şifre hatalı.")).toBeInTheDocument();
    expect(within(profileForm()).getAllByRole("alert")).toHaveLength(1);
    expect(toast.error).not.toHaveBeenCalled();
    expect(useAuthStore.getState().token).toBe("t");
  });

  it("lets a bootstrap admin user change their e-mail without tripping the reserved-username check", async () => {
    let body: unknown;
    useAuthStore.setState({ token: "t", user: { username: "admin", role: "ADMIN" } });
    useDefaults({ username: "admin", email: "admin@example.com" });
    server.use(
      http.put(`${API}/auth/profile`, async ({ request }) => {
        body = await request.json();
        return HttpResponse.json(
          ok({
            ...profileWire({
              username: "admin",
              email: "admin@example.com",
              email_pending: "ops@example.com",
            }),
            token: "fresh",
            expires_at: "2026-12-16T00:00:00Z",
          }),
        );
      }),
    );
    const user = userEvent.setup();
    renderWithQuery(<AccountSettings />);

    const email = await screen.findByLabelText("E-posta adresi");
    await user.clear(email);
    await user.type(email, "ops@example.com");
    await user.type(within(profileForm()).getByLabelText(/Mevcut şifre/), "Admin-Pass-1!");
    await user.click(screen.getByRole("button", { name: "Bilgileri kaydet" }));

    await waitFor(() =>
      expect(body).toEqual({
        email: "ops@example.com",
        current_password: "Admin-Pass-1!",
      }),
    );
    expect(
      await screen.findByText(/ops@example.com adresine doğrulama bağlantısı gönderildi/),
    ).toBeInTheDocument();
  });

  it("rejects renaming to a reserved username (deleted-x) client-side without calling the API", async () => {
    let calls = 0;
    useDefaults();
    server.use(
      http.put(`${API}/auth/profile`, () => {
        calls += 1;
        return HttpResponse.json(ok(profileWire()));
      }),
    );
    const user = userEvent.setup();
    renderWithQuery(<AccountSettings />);

    const username = await screen.findByLabelText("Kullanıcı adı");
    await user.clear(username);
    await user.type(username, "deleted-x");
    await user.click(screen.getByRole("button", { name: "Bilgileri kaydet" }));

    expect(
      await within(profileForm()).findByText("Bu kullanıcı adı sistem için ayrılmış."),
    ).toBeInTheDocument();
    expect(within(profileForm()).getAllByRole("alert")).toHaveLength(1);
    expect(toast.error).not.toHaveBeenCalled();
    expect(calls).toBe(0);
  });

  it("handles server RESERVED_USERNAME with one localized field error", async () => {
    let body: unknown;
    useDefaults();
    server.use(
      http.put(`${API}/auth/profile`, async ({ request }) => {
        body = await request.json();
        return HttpResponse.json(fail("RESERVED_USERNAME", "reserved on server"), { status: 400 });
      }),
    );
    const user = userEvent.setup();
    renderWithQuery(<AccountSettings />);

    const username = await screen.findByLabelText("Kullanıcı adı");
    await user.clear(username);
    await user.type(username, "internal-bot");
    await user.click(screen.getByRole("button", { name: "Bilgileri kaydet" }));

    await waitFor(() => expect(body).toEqual({ username: "internal-bot" }));
    expect(
      await within(profileForm()).findByText("Bu kullanıcı adı sistem için ayrılmış."),
    ).toBeInTheDocument();
    expect(within(profileForm()).getAllByRole("alert")).toHaveLength(1);
    expect(toast.error).not.toHaveBeenCalled();
  });
});

describe("AccountSettings username validation", () => {
  beforeEach(() => {
    useAuthStore.setState({ token: "t", user: { username: "ayse", role: "VIEWER" } });
    vi.spyOn(toast, "success").mockImplementation(() => "");
    vi.spyOn(toast, "error").mockImplementation(() => "");
  });

  it("handles server INVALID_USERNAME with one localized field error under the username", async () => {
    useDefaults();
    server.use(
      http.put(`${API}/auth/profile`, () =>
        HttpResponse.json(fail("INVALID_USERNAME", "Username is invalid"), { status: 400 }),
      ),
    );
    const user = userEvent.setup();
    renderWithQuery(<AccountSettings />);

    const username = await screen.findByLabelText("Kullanıcı adı");
    await user.clear(username);
    await user.type(username, "-bad name");
    await user.click(screen.getByRole("button", { name: "Bilgileri kaydet" }));

    expect(
      await within(profileForm()).findByText(
        "3–50 karakter kullanın; küçük harf veya rakamla başlamalı (a-z, 0-9, ., _, -).",
      ),
    ).toBeInTheDocument();
    expect(within(profileForm()).getAllByRole("alert")).toHaveLength(1);
    expect(toast.error).not.toHaveBeenCalled();
  });
});

describe("AccountSettings language", () => {
  beforeEach(() => {
    useAuthStore.setState({ token: "t", user: { username: "ayse", role: "VIEWER" } });
    vi.spyOn(toast, "success").mockImplementation(() => "");
    vi.spyOn(toast, "error").mockImplementation(() => "");
    refresh.mockClear();
    document.cookie = "NEXT_LOCALE=; max-age=0; path=/";
  });

  it("switches the UI at once and saves the profile locale", async () => {
    let body: unknown;
    useDefaults();
    server.use(
      http.put(`${API}/auth/profile`, async ({ request }) => {
        body = await request.json();
        return HttpResponse.json(
          ok({
            ...profileWire({ locale: "en" }),
            token: "fresh",
            expires_at: "2026-12-16T00:00:00Z",
          }),
        );
      }),
    );
    renderWithQuery(<AccountSettings />);

    const select = await screen.findByLabelText("Dil");
    await userEvent.setup().selectOptions(select, "en");

    // Applied to the UI before/independent of the save: cookie + router refresh.
    expect(refresh).toHaveBeenCalled();
    expect(document.documentElement.lang).toBe("en");
    await waitFor(() => expect(body).toEqual({ locale: "en" }));
    // The announcement speaks the language it announces.
    await waitFor(() => expect(toast.success).toHaveBeenCalledWith("Language preference updated."));
  });

  it("rolls the UI back to the previous language and reports the failure in it", async () => {
    useDefaults();
    server.use(
      http.put(`${API}/auth/profile`, () =>
        HttpResponse.json(fail("INTERNAL_ERROR", "boom"), { status: 500 }),
      ),
    );
    renderWithQuery(<AccountSettings />);

    await userEvent.setup().selectOptions(await screen.findByLabelText("Dil"), "en");

    // First the optimistic switch, then the rollback to the language the page started in.
    await waitFor(() => expect(toast.error).toHaveBeenCalledWith("Dil tercihi kaydedilemedi."));
    expect(refresh).toHaveBeenCalledTimes(2);
    expect(document.documentElement.lang).toBe("tr");
    expect(document.cookie).toContain("NEXT_LOCALE=tr");
  });
});
