import { screen, waitFor, within } from "@/test/rtl";
import userEvent from "@testing-library/user-event";
import { http, HttpResponse } from "msw";
import toast from "react-hot-toast";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { useAuthStore } from "@/features/auth/store/auth.store";
import { navigateTo } from "@/shared/lib/navigation";
import { API, fail, ok, server } from "@/test/msw/server";
import { renderWithQuery, waitForQuerySettled } from "@/test/utils";
import { AccountIdentitiesCard } from "./AccountIdentitiesCard";
import { authConfigHandler, identitiesHandler } from "./accountTestUtils";

vi.mock("@/shared/lib/navigation", () => ({ navigateTo: vi.fn() }));

const GOOGLE = { provider: "GOOGLE", email: "ayse@gmail.com" };

/** A refresh call would mean a 401 was mistaken for an expired access token. */
function refreshSpy() {
  const calls = { count: 0 };
  server.use(
    http.post(`${API}/auth/refresh`, () => {
      calls.count += 1;
      return HttpResponse.json(fail("INVALID_TOKEN", "no"), { status: 401 });
    }),
  );
  return calls;
}

describe("AccountIdentitiesCard", () => {
  beforeEach(() => {
    vi.mocked(navigateTo).mockClear();
    window.history.replaceState(null, "", "/account?tab=account");
    useAuthStore.setState({ token: "t", user: { username: "ayse", role: "VIEWER" } });
    vi.spyOn(toast, "success").mockImplementation(() => "");
    vi.spyOn(toast, "error").mockImplementation(() => "");
  });

  it("offers to connect Google when it is enabled and not linked yet", async () => {
    server.use(identitiesHandler([]), authConfigHandler(true));
    renderWithQuery(<AccountIdentitiesCard />);

    expect(await screen.findByRole("button", { name: "Google'ı bağla" })).toBeInTheDocument();
    expect(screen.getByText("Bağlı değil")).toBeInTheDocument();
  });

  it("hides the connect button when Google sign-in is disabled on the server", async () => {
    server.use(identitiesHandler([]), authConfigHandler(false));
    const { client } = renderWithQuery(<AccountIdentitiesCard />);

    expect(
      await screen.findByText("Bu sunucuda Google ile giriş etkin değil."),
    ).toBeInTheDocument();
    await waitForQuerySettled(client, ["auth", "config"], "success");
    expect(screen.queryByRole("button", { name: "Google'ı bağla" })).toBeNull();
  });

  it("verifies the password with credentials, then navigates to the authorize url", async () => {
    let credentials: string | undefined;
    let body: unknown;
    server.use(
      identitiesHandler([]),
      authConfigHandler(true),
      http.post(`${API}/account/identities/google`, async ({ request }) => {
        credentials = request.credentials;
        body = await request.json();
        return HttpResponse.json(
          ok({ authorize_url: "https://accounts.google.com/o/oauth2/auth?x=1" }),
        );
      }),
    );
    const user = userEvent.setup();
    renderWithQuery(<AccountIdentitiesCard />);

    await user.click(await screen.findByRole("button", { name: "Google'ı bağla" }));
    const dialog = await screen.findByRole("dialog");
    expect(within(dialog).getByRole("button", { name: "Devam et" })).toBeDisabled();
    await user.type(within(dialog).getByLabelText(/Mevcut şifre/), "Secret-1!");
    await user.click(within(dialog).getByRole("button", { name: "Devam et" }));

    await waitFor(() =>
      expect(navigateTo).toHaveBeenCalledWith("https://accounts.google.com/o/oauth2/auth?x=1"),
    );
    expect(body).toEqual({ password: "Secret-1!" });
    expect(credentials).toBe("include");
  });

  it("shows a wrong password (401) as a field error and does not sign the user out", async () => {
    const refresh = refreshSpy();
    server.use(
      identitiesHandler([]),
      authConfigHandler(true),
      http.post(`${API}/account/identities/google`, () =>
        HttpResponse.json(fail("INVALID_CREDENTIALS", "Invalid credentials"), { status: 401 }),
      ),
    );
    const user = userEvent.setup();
    renderWithQuery(<AccountIdentitiesCard />);

    await user.click(await screen.findByRole("button", { name: "Google'ı bağla" }));
    const dialog = await screen.findByRole("dialog");
    await user.type(within(dialog).getByLabelText(/Mevcut şifre/), "wrong");
    await user.click(within(dialog).getByRole("button", { name: "Devam et" }));

    expect(
      await within(dialog).findByText("Şifre hatalı. Lütfen tekrar deneyin."),
    ).toBeInTheDocument();
    expect(refresh.count).toBe(0);
    expect(useAuthStore.getState().token).toBe("t");
    expect(navigateTo).not.toHaveBeenCalled();
    // The dialog stays open for another try.
    expect(screen.getByRole("dialog")).toBeInTheDocument();
  });

  it("shows the linked Google e-mail and unlinks after a confirmation", async () => {
    let linked = true;
    let deleted = 0;
    server.use(
      http.get(`${API}/account/identities`, () =>
        HttpResponse.json(
          ok({
            identities: linked
              ? [
                  {
                    provider: "GOOGLE",
                    email: "ayse@gmail.com",
                    created_at: "2026-12-01T10:00:00Z",
                  },
                ]
              : [],
            has_password: true,
          }),
        ),
      ),
      authConfigHandler(true),
      http.delete(`${API}/account/identities/google`, () => {
        deleted += 1;
        linked = false;
        return new HttpResponse(null, { status: 204 });
      }),
    );
    const user = userEvent.setup();
    renderWithQuery(<AccountIdentitiesCard />);

    expect(await screen.findByText("ayse@gmail.com")).toBeInTheDocument();
    await user.click(screen.getByRole("button", { name: "Bağlantıyı kaldır" }));
    const dialog = await screen.findByRole("alertdialog");
    expect(deleted).toBe(0);
    await user.click(within(dialog).getByRole("button", { name: "Bağlantıyı kaldır" }));

    expect(await screen.findByRole("button", { name: "Google'ı bağla" })).toBeInTheDocument();
    expect(deleted).toBe(1);
    expect(toast.success).toHaveBeenCalledWith("Google bağlantısı kaldırıldı.");
  });

  it("explains that a password is needed first when unlinking is refused (409)", async () => {
    server.use(
      identitiesHandler([GOOGLE], false),
      authConfigHandler(true),
      http.delete(`${API}/account/identities/google`, () =>
        HttpResponse.json(fail("PASSWORD_REQUIRED", "set a password"), { status: 409 }),
      ),
    );
    const user = userEvent.setup();
    renderWithQuery(<AccountIdentitiesCard />);

    await user.click(await screen.findByRole("button", { name: "Bağlantıyı kaldır" }));
    const dialog = await screen.findByRole("alertdialog");
    await user.click(within(dialog).getByRole("button", { name: "Bağlantıyı kaldır" }));

    const note = await screen.findByRole("alert");
    expect(note).toHaveTextContent("önce bir şifre belirlemeniz gerekir");
    expect(within(note).getByRole("link", { name: "Şifre belirle" })).toHaveAttribute(
      "href",
      "#account-password",
    );
    // Still linked.
    expect(screen.getByText("ayse@gmail.com")).toBeInTheDocument();
  });

  it("announces a successful link on return (?linked=google) once and removes the parameter", async () => {
    window.history.replaceState(null, "", "/account?linked=google");
    server.use(identitiesHandler([GOOGLE]), authConfigHandler(true));
    renderWithQuery(<AccountIdentitiesCard />);

    await waitFor(() =>
      expect(toast.success).toHaveBeenCalledWith("Google hesabınız başarıyla bağlandı."),
    );
    expect(window.location.search).not.toContain("linked");
    expect(window.location.search).toContain("tab=account");
    expect(toast.success).toHaveBeenCalledTimes(1);
    expect(await screen.findByText("ayse@gmail.com")).toBeInTheDocument();
  });

  it("offers a retry when the list cannot be loaded", async () => {
    server.use(
      http.get(`${API}/account/identities`, () =>
        HttpResponse.json(fail("INTERNAL_ERROR", "boom"), { status: 500 }),
      ),
      authConfigHandler(true),
    );
    renderWithQuery(<AccountIdentitiesCard />);

    expect(await screen.findByText("Bağlı hesaplar yüklenemedi.")).toBeInTheDocument();
    expect(screen.getByRole("button", { name: "Tekrar dene" })).toBeInTheDocument();
  });
});
