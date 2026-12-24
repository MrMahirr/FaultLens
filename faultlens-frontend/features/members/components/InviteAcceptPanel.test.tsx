import userEvent from "@testing-library/user-event";
import { delay, http, HttpResponse } from "msw";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { act, screen, waitFor } from "@/test/rtl";
import { API, fail, ok, server } from "@/test/msw/server";
import { renderWithQuery } from "@/test/utils";
import { createQueryClient } from "@/shared/lib/queryClient";
import { SESSION_COOKIE, useAuthStore } from "@/features/auth/store/auth.store";
import { readPendingInvite, savePendingInvite } from "@/features/auth/lib/pendingInvite";
import { workspaceKeys } from "@/features/workspaces/api/useWorkspacesQuery";
import { accountToken, previewWire, signInAccount } from "../testing/fixtures";
import { InviteAcceptPanel } from "./InviteAcceptPanel";

const replace = vi.fn();
const navigateTo = vi.fn();
vi.mock("next/navigation", () => ({
  useRouter: () => ({ push: vi.fn(), replace }),
  usePathname: () => "/invite",
  useSearchParams: () => new URLSearchParams(),
}));
vi.mock("@/shared/lib/navigation", () => ({ navigateTo: (url: string) => navigateTo(url) }));

const TOKEN = "invite-secret-token";

const JOINED_WORKSPACE = {
  id: 10,
  slug: "acme",
  name: "Acme Corp",
  type: "COMPANY",
  role: "MEMBER",
  projects: [{ id: 101, slug: "api", name: "API Service", role: "VIEWER" }],
};

function servePreview(overrides: Record<string, unknown> = {}) {
  const seen: Array<{ authorization: string | null; body: unknown }> = [];
  server.use(
    http.get(`${API}/auth/config`, () =>
      HttpResponse.json(ok({ registration_enabled: true, google_enabled: false })),
    ),
    http.post(`${API}/invitations/preview`, async ({ request }) => {
      seen.push({
        authorization: request.headers.get("authorization"),
        body: await request.json(),
      });
      return HttpResponse.json(ok(previewWire(overrides)));
    }),
  );
  return seen;
}

function previewFails(code: string, status = 400) {
  server.use(
    http.get(`${API}/auth/config`, () => HttpResponse.json(ok({}))),
    http.post(`${API}/invitations/preview`, () =>
      HttpResponse.json(fail(code, "English server text"), { status }),
    ),
  );
}

function serveAccept(handler: () => Response | Promise<Response>) {
  const calls = { count: 0, authorization: null as string | null, body: null as unknown };
  server.use(
    http.post(`${API}/invitations/accept`, async ({ request }) => {
      calls.count += 1;
      calls.authorization = request.headers.get("authorization");
      calls.body = await request.json();
      return handler();
    }),
    http.get(`${API}/workspaces`, () => HttpResponse.json(ok([JOINED_WORKSPACE]))),
  );
  return calls;
}

describe("InviteAcceptPanel", () => {
  beforeEach(() => {
    replace.mockReset();
    navigateTo.mockReset();
    sessionStorage.clear();
    useAuthStore.setState({ token: null, user: null });
    window.history.replaceState(null, "", "/invite");
  });

  describe("reading the link", () => {
    it("takes the token from the fragment, keeps it for the sign-in and clears the address bar", async () => {
      const seen = servePreview();
      window.history.replaceState(null, "", "/invite#token=" + TOKEN);
      renderWithQuery(<InviteAcceptPanel />);

      await waitFor(() => expect(window.location.hash).toBe(""));
      expect(window.location.href).not.toContain(TOKEN);
      expect(readPendingInvite()).toBe(TOKEN);
      await screen.findByRole("heading", { name: "Acme Corp çalışma alanına davet edildiniz" });
      expect(seen[0].body).toEqual({ token: TOKEN });
    });

    it("finds the token again after a sign-in brought the person back without the fragment", async () => {
      const seen = servePreview();
      savePendingInvite(TOKEN);
      renderWithQuery(<InviteAcceptPanel />);

      await screen.findByRole("heading", { name: "Acme Corp çalışma alanına davet edildiniz" });
      expect(seen[0].body).toEqual({ token: TOKEN });
    });

    it("takes a second link opened in the same tab: new token, new preview, address bar scrubbed", async () => {
      const seen = servePreview();
      renderWithQuery(<InviteAcceptPanel initialToken={null} />);
      expect(
        screen.getByRole("heading", { name: "Davet bağlantısı bulunamadı" }),
      ).toBeInTheDocument();

      act(() => {
        window.history.replaceState(null, "", "/invite#token=second-token");
        window.dispatchEvent(new HashChangeEvent("hashchange"));
      });

      await screen.findByRole("heading", { name: "Acme Corp çalışma alanına davet edildiniz" });
      expect(seen.map((call) => call.body)).toEqual([{ token: "second-token" }]);
      expect(readPendingInvite()).toBe("second-token");
      expect(window.location.hash).toBe("");
    });

    it("forgets the end state of an earlier link when a new one arrives", async () => {
      previewFails("TOKEN_EXPIRED");
      renderWithQuery(<InviteAcceptPanel initialToken="old-token" />);
      await screen.findByRole("heading", { name: "Davetin süresi dolmuş" });

      server.use(
        http.post(`${API}/invitations/preview`, () => HttpResponse.json(ok(previewWire()))),
      );
      act(() => {
        window.history.replaceState(null, "", "/invite#token=fresh-token");
        window.dispatchEvent(new HashChangeEvent("hashchange"));
      });

      expect(await screen.findByRole("heading", { name: /davet edildiniz/ })).toBeInTheDocument();
    });

    it("never puts the token in a query string or a cache key", async () => {
      servePreview();
      const { client } = renderWithQuery(<InviteAcceptPanel initialToken={TOKEN} />);

      await screen.findByRole("heading", { name: "Acme Corp çalışma alanına davet edildiniz" });
      expect(window.location.search).toBe("");
      expect(
        JSON.stringify(
          client
            .getQueryCache()
            .getAll()
            .map((q) => q.queryKey),
        ),
      ).not.toContain(TOKEN);
      expect(
        JSON.stringify(
          client
            .getMutationCache()
            .getAll()
            .map((m) => m.state.variables ?? null),
        ),
      ).not.toContain(TOKEN);
    });

    it("sends the preview without an Authorization header, even when signed in", async () => {
      const seen = servePreview();
      signInAccount(5, "ayse");
      renderWithQuery(<InviteAcceptPanel initialToken={TOKEN} />);

      await screen.findByRole("button", { name: "Daveti kabul et" });
      expect(seen).toHaveLength(1);
      expect(seen[0].authorization).toBeNull();
    });

    it("says the link is missing when there is no token at all", () => {
      renderWithQuery(<InviteAcceptPanel initialToken={null} />);
      expect(
        screen.getByRole("heading", { name: "Davet bağlantısı bulunamadı" }),
      ).toBeInTheDocument();
    });
  });

  describe("states of the preview", () => {
    it("shows an invalid link and forgets the remembered token", async () => {
      savePendingInvite(TOKEN);
      previewFails("INVALID_TOKEN");
      renderWithQuery(<InviteAcceptPanel />);

      expect(
        await screen.findByRole("heading", { name: "Davet bağlantısı geçersiz" }),
      ).toBeInTheDocument();
      expect(
        screen.getByText(/Bağlantı geçersiz, daha önce kullanılmış ya da iptal edilmiş/),
      ).toBeInTheDocument();
      expect(screen.queryByText("English server text")).not.toBeInTheDocument();
      expect(readPendingInvite()).toBeNull();
    });

    it("shows an expired link and forgets the remembered token", async () => {
      savePendingInvite(TOKEN);
      previewFails("TOKEN_EXPIRED");
      renderWithQuery(<InviteAcceptPanel />);

      expect(
        await screen.findByRole("heading", { name: "Davetin süresi dolmuş" }),
      ).toBeInTheDocument();
      expect(readPendingInvite()).toBeNull();
    });

    it("keeps the token and offers a retry when the server cannot be reached", async () => {
      savePendingInvite(TOKEN);
      let calls = 0;
      server.use(
        http.get(`${API}/auth/config`, () => HttpResponse.json(ok({}))),
        http.post(`${API}/invitations/preview`, () => {
          calls += 1;
          return calls === 1 ? HttpResponse.error() : HttpResponse.json(ok(previewWire()));
        }),
      );
      renderWithQuery(<InviteAcceptPanel />);

      expect(
        await screen.findByRole("heading", { name: "Davet şimdi kontrol edilemedi" }),
      ).toBeInTheDocument();
      expect(readPendingInvite()).toBe(TOKEN);
      await userEvent.setup().click(screen.getByRole("button", { name: "Tekrar deneyin" }));
      expect(
        await screen.findByRole("heading", { name: "Acme Corp çalışma alanına davet edildiniz" }),
      ).toBeInTheDocument();
    });

    it("says how long to wait when the preview is rate limited, not that the server is down", async () => {
      savePendingInvite(TOKEN);
      server.use(
        http.get(`${API}/auth/config`, () => HttpResponse.json(ok({}))),
        http.post(`${API}/invitations/preview`, () =>
          HttpResponse.json(fail("RATE_LIMITED", "English"), {
            status: 429,
            headers: { "Retry-After": "1800" },
          }),
        ),
      );
      renderWithQuery(<InviteAcceptPanel />);

      expect(
        await screen.findByText(/Yaklaşık 30 dakika sonra tekrar deneyin/),
      ).toBeInTheDocument();
      expect(screen.queryByText(/sunucuya ulaşamadık/)).not.toBeInTheDocument();
      expect(readPendingInvite()).toBe(TOKEN);
    });

    it("shows a loading state first", () => {
      servePreview();
      renderWithQuery(<InviteAcceptPanel initialToken={TOKEN} />);
      expect(screen.getByRole("status")).toHaveAttribute("aria-busy", "true");
    });

    it("lists who invited, as what, to which address and until when", async () => {
      servePreview();
      renderWithQuery(<InviteAcceptPanel initialToken={TOKEN} />);

      await screen.findByRole("heading", { name: /davet edildiniz/ });
      expect(screen.getByText("alice")).toBeInTheDocument();
      expect(screen.getByText("n***@acme.com")).toBeInTheDocument();
      expect(screen.getByText("Firma alanı")).toBeInTheDocument();
    });
  });

  describe("signed out", () => {
    it("sends an address with an account to sign in, and accepts nothing on its own", async () => {
      servePreview({ account_exists: true });
      const accept = serveAccept(() => HttpResponse.json(ok(JOINED_WORKSPACE)));
      renderWithQuery(<InviteAcceptPanel initialToken={TOKEN} />);

      expect(await screen.findByRole("link", { name: "Giriş yap" })).toHaveAttribute(
        "href",
        "/login",
      );
      expect(screen.queryByRole("textbox")).not.toBeInTheDocument();
      expect(accept.count).toBe(0);
    });

    it("registers a new address with a username and a password, without a session header", async () => {
      servePreview();
      let registered: { authorization: string | null; body: Record<string, unknown> } | undefined;
      server.use(
        http.post(`${API}/invitations/register`, async ({ request }) => {
          registered = {
            authorization: request.headers.get("authorization"),
            body: (await request.json()) as Record<string, unknown>,
          };
          return HttpResponse.json(
            ok({ token: accountToken(9, "newbie"), expires_at: "x", must_change_password: false }),
            { status: 201 },
          );
        }),
        http.get(`${API}/workspaces`, () => HttpResponse.json(ok([JOINED_WORKSPACE]))),
      );
      savePendingInvite(TOKEN);
      renderWithQuery(<InviteAcceptPanel initialToken={TOKEN} />);
      const user = userEvent.setup();

      await user.type(await screen.findByLabelText(/Kullanıcı adı/), "Newbie");
      await user.type(screen.getByLabelText("Şifre"), "Str0ng!Passw0rd");
      await user.type(screen.getByLabelText("Şifre (tekrar)"), "Str0ng!Passw0rd");
      await user.click(screen.getByRole("button", { name: "Hesap oluştur ve katıl" }));

      expect(
        await screen.findByRole("heading", { name: "Acme Corp çalışma alanına katıldınız" }),
      ).toBeInTheDocument();
      expect(registered?.authorization).toBeNull();
      expect(registered?.body).toMatchObject({
        token: TOKEN,
        username: "newbie",
        password: "Str0ng!Passw0rd",
      });
      // The new account is signed in and the token is used up.
      expect(useAuthStore.getState().token).toBe(accountToken(9, "newbie"));
      expect(readPendingInvite()).toBeNull();
    });

    it("keeps the typed values and names a taken username on its field", async () => {
      servePreview();
      server.use(
        http.post(`${API}/invitations/register`, () =>
          HttpResponse.json(fail("USERNAME_TAKEN", "English server text"), { status: 409 }),
        ),
      );
      renderWithQuery(<InviteAcceptPanel initialToken={TOKEN} />);
      const user = userEvent.setup();

      await user.type(await screen.findByLabelText(/Kullanıcı adı/), "newbie");
      await user.type(screen.getByLabelText("Şifre"), "Str0ng!Passw0rd");
      await user.type(screen.getByLabelText("Şifre (tekrar)"), "Str0ng!Passw0rd");
      await user.click(screen.getByRole("button", { name: "Hesap oluştur ve katıl" }));

      await waitFor(() =>
        expect(screen.getByLabelText(/Kullanıcı adı/)).toHaveAttribute("aria-invalid", "true"),
      );
      expect(screen.getByText(/Bu kullanıcı adı alınmış/)).toBeInTheDocument();
      expect(screen.queryByText("English server text")).not.toBeInTheDocument();
      expect(useAuthStore.getState().token).toBeNull();
    });

    it("counts the registration as done when register answered, even if the workspace lookup fails (production retry settings)", async () => {
      servePreview();
      let registerCalls = 0;
      server.use(
        http.post(`${API}/invitations/register`, () => {
          registerCalls += 1;
          return HttpResponse.json(
            ok({ token: accountToken(9, "newbie"), expires_at: "x", must_change_password: false }),
            { status: 201 },
          );
        }),
        http.get(`${API}/workspaces`, () =>
          HttpResponse.json(fail("INTERNAL_ERROR", "boom"), { status: 500 }),
        ),
      );
      savePendingInvite(TOKEN);
      renderWithQuery(<InviteAcceptPanel initialToken={TOKEN} />, createQueryClient());
      const user = userEvent.setup();

      await user.type(await screen.findByLabelText(/Kullanıcı adı/), "newbie");
      await user.type(screen.getByLabelText("Şifre"), "Str0ng!Passw0rd");
      await user.type(screen.getByLabelText("Şifre (tekrar)"), "Str0ng!Passw0rd");
      await user.click(screen.getByRole("button", { name: "Hesap oluştur ve katıl" }));

      await waitFor(() => expect(replace).toHaveBeenCalledWith("/dashboard"));
      expect(registerCalls).toBe(1);
      expect(useAuthStore.getState().token).toBe(accountToken(9, "newbie"));
      expect(readPendingInvite()).toBeNull();
      expect(
        screen.queryByRole("heading", { name: "Davet bağlantısı geçersiz" }),
      ).not.toBeInTheDocument();
    });

    it("opens a joined workspace without projects on its own page, not on an error", async () => {
      servePreview();
      server.use(
        http.post(`${API}/invitations/register`, () =>
          HttpResponse.json(
            ok({ token: accountToken(9, "newbie"), expires_at: "x", must_change_password: false }),
            { status: 201 },
          ),
        ),
        http.get(`${API}/workspaces`, () =>
          HttpResponse.json(ok([{ ...JOINED_WORKSPACE, projects: [] }])),
        ),
      );
      renderWithQuery(<InviteAcceptPanel initialToken={TOKEN} />);
      const user = userEvent.setup();

      await user.type(await screen.findByLabelText(/Kullanıcı adı/), "newbie");
      await user.type(screen.getByLabelText("Şifre"), "Str0ng!Passw0rd");
      await user.type(screen.getByLabelText("Şifre (tekrar)"), "Str0ng!Passw0rd");
      await user.click(screen.getByRole("button", { name: "Hesap oluştur ve katıl" }));
      await user.click(await screen.findByRole("button", { name: "Çalışma alanını aç" }));

      expect(replace).toHaveBeenCalledWith("/w/acme");
    });
  });

  describe("a registration that the server refuses for good", () => {
    async function submitRegistration() {
      const user = userEvent.setup();
      await user.type(await screen.findByLabelText(/Kullanıcı adı/), "newbie");
      await user.type(screen.getByLabelText("Şifre"), "Str0ng!Passw0rd");
      await user.type(screen.getByLabelText("Şifre (tekrar)"), "Str0ng!Passw0rd");
      await user.click(screen.getByRole("button", { name: "Hesap oluştur ve katıl" }));
    }

    it.each([
      ["INVALID_TOKEN", "Davet bağlantısı geçersiz"],
      ["TOKEN_EXPIRED", "Davetin süresi dolmuş"],
    ])("ends on %s as a final state and forgets the token", async (code, heading) => {
      servePreview();
      server.use(
        http.post(`${API}/invitations/register`, () =>
          HttpResponse.json(fail(code, "English"), { status: 400 }),
        ),
      );
      savePendingInvite(TOKEN);
      renderWithQuery(<InviteAcceptPanel initialToken={TOKEN} />);

      await submitRegistration();

      expect(await screen.findByRole("heading", { name: heading })).toBeInTheDocument();
      expect(screen.queryByLabelText(/Kullanıcı adı/)).not.toBeInTheDocument();
      expect(readPendingInvite()).toBeNull();
    });

    it("asks the preview again when the address got an account meanwhile, and shows the sign-in", async () => {
      const seen = servePreview();
      server.use(
        http.post(`${API}/invitations/register`, () =>
          HttpResponse.json(fail("EMAIL_TAKEN", "English"), { status: 409 }),
        ),
      );
      savePendingInvite(TOKEN);
      renderWithQuery(<InviteAcceptPanel initialToken={TOKEN} />);
      await screen.findByLabelText(/Kullanıcı adı/);

      // From now on the address has an account.
      server.use(
        http.post(`${API}/invitations/preview`, () =>
          HttpResponse.json(ok(previewWire({ account_exists: true }))),
        ),
      );
      await submitRegistration();

      expect(await screen.findByRole("link", { name: "Giriş yap" })).toHaveAttribute(
        "href",
        "/login",
      );
      expect(screen.queryByLabelText(/Kullanıcı adı/)).not.toBeInTheDocument();
      expect(seen).toHaveLength(1);
      expect(readPendingInvite()).toBe(TOKEN);
    });
  });

  describe("a session the server no longer knows", () => {
    const sessionMarkerSet = () => document.cookie.includes(`${SESSION_COOKIE}=`);
    function leaveStaleSession() {
      // What a reload leaves behind when the server revoked the session: the remembered user and the
      // marker cookie, but no access token.
      useAuthStore.setState({ token: null, user: { username: "ayse", role: "ADMIN" } });
      document.cookie = `${SESSION_COOKIE}=${Math.floor(Date.now() / 1000) + 3600}; path=/`;
    }

    it("drops the stale local session at once when it cannot be restored, and keeps the invitation", async () => {
      servePreview({ account_exists: true });
      server.use(
        http.post(`${API}/auth/refresh`, () =>
          HttpResponse.json(fail("AUTH_FAILED", "Session expired"), { status: 401 }),
        ),
      );
      leaveStaleSession();
      savePendingInvite(TOKEN);
      renderWithQuery(<InviteAcceptPanel />);

      expect(await screen.findByRole("link", { name: "Giriş yap" })).toHaveAttribute(
        "href",
        "/login",
      );
      await waitFor(() => expect(useAuthStore.getState().user).toBeNull());
      // The marker is gone, so proxy.ts does not bounce /login to /dashboard (and AuthGuard never logs out).
      expect(sessionMarkerSet()).toBe(false);
      expect(readPendingInvite()).toBe(TOKEN);
    });

    it("keeps the local session when the restore failed only because the server could not be reached", async () => {
      servePreview({ account_exists: true });
      server.use(http.post(`${API}/auth/refresh`, () => HttpResponse.error()));
      leaveStaleSession();
      savePendingInvite(TOKEN);
      renderWithQuery(<InviteAcceptPanel />);

      await screen.findByRole("link", { name: "Giriş yap" });
      expect(useAuthStore.getState().user).not.toBeNull();
      expect(sessionMarkerSet()).toBe(true);
      expect(readPendingInvite()).toBe(TOKEN);
    });

    it("does not save a token again that the preview already declared dead", async () => {
      previewFails("INVALID_TOKEN");
      server.use(
        http.post(`${API}/auth/refresh`, async () => {
          // The refresh answers after the preview did.
          await delay(150);
          return HttpResponse.json(fail("AUTH_FAILED", "Session expired"), { status: 401 });
        }),
      );
      leaveStaleSession();
      savePendingInvite(TOKEN);
      renderWithQuery(<InviteAcceptPanel />);

      await screen.findByRole("heading", { name: "Davet bağlantısı geçersiz" });
      expect(readPendingInvite()).toBeNull();
      await waitFor(() => expect(useAuthStore.getState().user).toBeNull());
      expect(readPendingInvite()).toBeNull();
    });

    it("acts once: a second link opened after registering does not wipe the new session", async () => {
      servePreview();
      server.use(
        http.post(`${API}/auth/refresh`, () =>
          HttpResponse.json(fail("AUTH_FAILED", "Session expired"), { status: 401 }),
        ),
        http.post(`${API}/invitations/register`, () =>
          HttpResponse.json(
            ok({ token: accountToken(9, "newbie"), expires_at: "x", must_change_password: false }),
            { status: 201 },
          ),
        ),
        http.get(`${API}/workspaces`, () => HttpResponse.json(ok([JOINED_WORKSPACE]))),
      );
      leaveStaleSession();
      savePendingInvite(TOKEN);
      renderWithQuery(<InviteAcceptPanel />);
      const user = userEvent.setup();

      await user.type(await screen.findByLabelText(/Kullanıcı adı/), "newbie");
      await user.type(screen.getByLabelText("Şifre"), "Str0ng!Passw0rd");
      await user.type(screen.getByLabelText("Şifre (tekrar)"), "Str0ng!Passw0rd");
      await user.click(screen.getByRole("button", { name: "Hesap oluştur ve katıl" }));
      await screen.findByRole("heading", { name: "Acme Corp çalışma alanına katıldınız" });

      act(() => {
        window.history.replaceState(null, "", "/invite#token=second-token");
        window.dispatchEvent(new HashChangeEvent("hashchange"));
      });

      expect(await screen.findByRole("button", { name: "Daveti kabul et" })).toBeInTheDocument();
      expect(useAuthStore.getState().token).toBe(accountToken(9, "newbie"));
      expect(useAuthStore.getState().user?.username).toBe("newbie");
    });

    it("ends an expired session on accept as signed out, with the invitation kept and no jump to /login", async () => {
      servePreview({ account_exists: true });
      serveAccept(() => HttpResponse.json(fail("UNAUTHORIZED", "expired"), { status: 401 }));
      server.use(
        http.post(`${API}/auth/refresh`, () =>
          HttpResponse.json(fail("AUTH_FAILED", "Session expired"), { status: 401 }),
        ),
      );
      signInAccount(5, "ayse");
      savePendingInvite(TOKEN);
      renderWithQuery(<InviteAcceptPanel />);

      await userEvent.setup().click(await screen.findByRole("button", { name: "Daveti kabul et" }));

      expect(await screen.findByRole("link", { name: "Giriş yap" })).toBeInTheDocument();
      expect(useAuthStore.getState().token).toBeNull();
      expect(useAuthStore.getState().user).toBeNull();
      expect(readPendingInvite()).toBe(TOKEN);
      expect(navigateTo).not.toHaveBeenCalled();
    });

    it("does not end the session on accept when the renewal could not reach the server", async () => {
      servePreview({ account_exists: true });
      serveAccept(() => HttpResponse.json(fail("UNAUTHORIZED", "expired"), { status: 401 }));
      server.use(http.post(`${API}/auth/refresh`, () => HttpResponse.error()));
      signInAccount(5, "ayse");
      savePendingInvite(TOKEN);
      renderWithQuery(<InviteAcceptPanel />);

      await userEvent.setup().click(await screen.findByRole("button", { name: "Daveti kabul et" }));

      await waitFor(() => expect(screen.getByRole("alert")).toBeInTheDocument());
      expect(useAuthStore.getState().token).not.toBeNull();
      expect(readPendingInvite()).toBe(TOKEN);
      expect(navigateTo).not.toHaveBeenCalled();
    });
  });

  describe("signed in", () => {
    it("accepts only after a click, with the session, and clears the token", async () => {
      servePreview({ account_exists: true });
      const accept = serveAccept(() => HttpResponse.json(ok(JOINED_WORKSPACE)));
      signInAccount(5, "ayse");
      savePendingInvite(TOKEN);
      renderWithQuery(<InviteAcceptPanel />);
      const user = userEvent.setup();

      const button = await screen.findByRole("button", { name: "Daveti kabul et" });
      expect(accept.count).toBe(0);
      expect(screen.getByText(/Giriş yapan hesap: ayse/)).toBeInTheDocument();

      await user.click(button);

      expect(
        await screen.findByRole("heading", { name: "Acme Corp çalışma alanına katıldınız" }),
      ).toBeInTheDocument();
      expect(accept.count).toBe(1);
      expect(accept.authorization).toMatch(/^Bearer /);
      expect(accept.body).toEqual({ token: TOKEN });
      expect(readPendingInvite()).toBeNull();

      await user.click(screen.getByRole("button", { name: "Çalışma alanını aç" }));
      expect(replace).toHaveBeenCalledWith("/w/acme/p/api/dashboard");
    });

    it("refreshes the workspace list after joining", async () => {
      servePreview();
      serveAccept(() => HttpResponse.json(ok(JOINED_WORKSPACE)));
      signInAccount(5, "ayse");
      const { client } = renderWithQuery(<InviteAcceptPanel initialToken={TOKEN} />);
      const invalidate = vi.spyOn(client, "invalidateQueries");

      await userEvent.setup().click(await screen.findByRole("button", { name: "Daveti kabul et" }));
      await screen.findByRole("heading", { name: /katıldın/ });
      expect(invalidate).toHaveBeenCalledWith({ queryKey: ["workspaces"] });
    });

    it("asks for the new password first when the session must change it", async () => {
      servePreview();
      const accept = serveAccept(() => HttpResponse.json(ok(JOINED_WORKSPACE)));
      signInAccount(5, "ayse", true);
      renderWithQuery(<InviteAcceptPanel initialToken={TOKEN} />);

      expect(await screen.findByRole("link", { name: "Şifrenizi değiştirin" })).toHaveAttribute(
        "href",
        "/change-password",
      );
      expect(screen.queryByRole("button", { name: "Daveti kabul et" })).not.toBeInTheDocument();
      expect(accept.count).toBe(0);
    });

    it("offers another account to a person who has to change the password first", async () => {
      servePreview();
      server.use(http.post(`${API}/auth/logout`, () => new HttpResponse(null, { status: 204 })));
      signInAccount(5, "ayse", true);
      savePendingInvite(TOKEN);
      renderWithQuery(<InviteAcceptPanel />);
      const user = userEvent.setup();

      await user.click(await screen.findByRole("button", { name: "Başka bir hesapla devam edin" }));

      expect(navigateTo).toHaveBeenCalledWith("/invite");
      expect(readPendingInvite()).toBe(TOKEN);
    });

    it('drops the invitation on "not now": signed in goes to the dashboard, signed out to the sign-in', async () => {
      servePreview({ account_exists: true });
      signInAccount(5, "ayse");
      savePendingInvite(TOKEN);
      renderWithQuery(<InviteAcceptPanel />);

      await userEvent.setup().click(await screen.findByRole("button", { name: "Şimdi değil" }));

      expect(readPendingInvite()).toBeNull();
      expect(replace).toHaveBeenCalledWith("/dashboard");
    });

    it('drops the invitation on "not now" for a signed-out visitor too', async () => {
      servePreview({ account_exists: true });
      savePendingInvite(TOKEN);
      renderWithQuery(<InviteAcceptPanel />);

      await userEvent.setup().click(await screen.findByRole("button", { name: "Şimdi değil" }));

      expect(readPendingInvite()).toBeNull();
      expect(replace).toHaveBeenCalledWith("/login");
    });

    it("offers a signed-in person on a dead link the account page, not the sign-in page", async () => {
      previewFails("TOKEN_EXPIRED");
      signInAccount(5, "ayse");
      renderWithQuery(<InviteAcceptPanel initialToken={TOKEN} />);

      expect(await screen.findByRole("link", { name: "Hesap ayarlarına dön" })).toHaveAttribute(
        "href",
        "/account?tab=account",
      );
      expect(screen.queryByRole("link", { name: "Giriş sayfasına dön" })).not.toBeInTheDocument();
    });

    it("says it is for another account, with the masked address, and keeps the token for the right one", async () => {
      servePreview({ account_exists: true });
      server.use(http.post(`${API}/auth/logout`, () => new HttpResponse(null, { status: 204 })));
      serveAccept(() =>
        HttpResponse.json(
          {
            success: false,
            error: {
              code: "INVITATION_EMAIL_MISMATCH",
              message: "English",
              details: ["n***@acme.com"],
              timestamp: "x",
            },
          },
          { status: 403 },
        ),
      );
      signInAccount(5, "ayse");
      savePendingInvite(TOKEN);
      renderWithQuery(<InviteAcceptPanel />);
      const user = userEvent.setup();

      await user.click(await screen.findByRole("button", { name: "Daveti kabul et" }));

      expect(
        await screen.findByRole("heading", { name: "Bu davet başka bir hesap için" }),
      ).toBeInTheDocument();
      expect(
        screen.getByText(/n\*\*\*@acme\.com adresine gönderildi, ama ayse hesabıyla/),
      ).toBeInTheDocument();
      expect(readPendingInvite()).toBe(TOKEN);

      await user.click(screen.getByRole("button", { name: "Hesap değiştir" }));
      expect(navigateTo).toHaveBeenCalledWith("/invite");
      expect(readPendingInvite()).toBe(TOKEN);
    });

    it('"Hesap değiştir" signs out here, revokes the session on the server and keeps the invitation', async () => {
      servePreview({ account_exists: true });
      let revoked = 0;
      server.use(
        http.post(`${API}/auth/logout`, () => {
          revoked += 1;
          return new HttpResponse(null, { status: 204 });
        }),
      );
      serveAccept(() =>
        HttpResponse.json(fail("INVITATION_EMAIL_MISMATCH", "English"), { status: 403 }),
      );
      signInAccount(5, "ayse");
      document.cookie = `${SESSION_COOKIE}=${Math.floor(Date.now() / 1000) + 3600}; path=/`;
      savePendingInvite(TOKEN);
      renderWithQuery(<InviteAcceptPanel />);
      const user = userEvent.setup();

      await user.click(await screen.findByRole("button", { name: "Daveti kabul et" }));
      await user.click(await screen.findByRole("button", { name: "Hesap değiştir" }));

      await waitFor(() => expect(revoked).toBe(1));
      expect(useAuthStore.getState().token).toBeNull();
      expect(useAuthStore.getState().user).toBeNull();
      expect(document.cookie).not.toContain(`${SESSION_COOKIE}=`);
      expect(readPendingInvite()).toBe(TOKEN);
      expect(navigateTo).toHaveBeenCalledWith("/invite");
    });

    it("sends an unverified account to its account page", async () => {
      servePreview({ account_exists: true });
      serveAccept(() => HttpResponse.json(fail("EMAIL_NOT_VERIFIED", "English"), { status: 403 }));
      signInAccount(5, "ayse");
      savePendingInvite(TOKEN);
      renderWithQuery(<InviteAcceptPanel />);

      await userEvent.setup().click(await screen.findByRole("button", { name: "Daveti kabul et" }));

      expect(
        await screen.findByRole("heading", { name: "Önce e-postanızı doğrulayın" }),
      ).toBeInTheDocument();
      expect(screen.getByRole("link", { name: "Hesap ayarlarına git" })).toHaveAttribute(
        "href",
        "/account?tab=account",
      );
      expect(readPendingInvite()).toBe(TOKEN);
    });

    it("tells a company-managed account it cannot join, and offers another account", async () => {
      servePreview({ account_exists: true });
      serveAccept(() => HttpResponse.json(fail("ACCOUNT_MANAGED", "English"), { status: 409 }));
      signInAccount(5, "staff.one");
      renderWithQuery(<InviteAcceptPanel initialToken={TOKEN} />);

      await userEvent.setup().click(await screen.findByRole("button", { name: "Daveti kabul et" }));

      expect(
        await screen.findByRole("heading", { name: "Bu hesap katılamaz" }),
      ).toBeInTheDocument();
      expect(screen.getByRole("button", { name: "Hesap değiştir" })).toBeInTheDocument();
    });

    it("sends an already-member to the workspace of the invitation, not to wherever the dashboard opens", async () => {
      servePreview({ account_exists: true });
      serveAccept(() => HttpResponse.json(fail("ALREADY_MEMBER", "English"), { status: 409 }));
      signInAccount(5, "ayse");
      savePendingInvite(TOKEN);
      renderWithQuery(<InviteAcceptPanel />);

      await userEvent.setup().click(await screen.findByRole("button", { name: "Daveti kabul et" }));

      const open = await screen.findByRole("link", { name: "Panele git" });
      await waitFor(() => expect(open).toHaveAttribute("href", "/w/acme"));
    });

    it("says the person is already a member, and drops the token", async () => {
      servePreview({ account_exists: true });
      serveAccept(() => HttpResponse.json(fail("ALREADY_MEMBER", "English"), { status: 409 }));
      signInAccount(5, "ayse");
      savePendingInvite(TOKEN);
      renderWithQuery(<InviteAcceptPanel />);

      await userEvent.setup().click(await screen.findByRole("button", { name: "Daveti kabul et" }));

      expect(await screen.findByRole("heading", { name: "Zaten üyesiniz" })).toBeInTheDocument();
      expect(readPendingInvite()).toBeNull();
    });

    it.each([
      ["INVALID_TOKEN", "Davet bağlantısı geçersiz"],
      ["TOKEN_EXPIRED", "Davetin süresi dolmuş"],
    ])("ends on %s and drops the token", async (code, heading) => {
      servePreview({ account_exists: true });
      serveAccept(() => HttpResponse.json(fail(code, "English"), { status: 400 }));
      signInAccount(5, "ayse");
      savePendingInvite(TOKEN);
      renderWithQuery(<InviteAcceptPanel />);

      await userEvent.setup().click(await screen.findByRole("button", { name: "Daveti kabul et" }));

      expect(await screen.findByRole("heading", { name: heading })).toBeInTheDocument();
      expect(readPendingInvite()).toBeNull();
    });

    it("links the already-member view directly only when one workspace matches name and type", async () => {
      servePreview({ account_exists: true });
      serveAccept(() => HttpResponse.json(fail("ALREADY_MEMBER", "English"), { status: 409 }));
      server.use(
        http.get(`${API}/workspaces`, () =>
          HttpResponse.json(
            ok([
              { ...JOINED_WORKSPACE, id: 11, slug: "acme-personal", type: "PERSONAL" },
              JOINED_WORKSPACE,
            ]),
          ),
        ),
      );
      signInAccount(5, "ayse");
      renderWithQuery(<InviteAcceptPanel initialToken={TOKEN} />);

      await userEvent.setup().click(await screen.findByRole("button", { name: "Daveti kabul et" }));

      const open = await screen.findByRole("link", { name: "Panele git" });
      await waitFor(() => expect(open).toHaveAttribute("href", "/w/acme"));
    });

    it("sends the already-member view to the dashboard when two workspaces share name and type", async () => {
      servePreview({ account_exists: true });
      serveAccept(() => HttpResponse.json(fail("ALREADY_MEMBER", "English"), { status: 409 }));
      server.use(
        http.get(`${API}/workspaces`, () =>
          HttpResponse.json(
            ok([JOINED_WORKSPACE, { ...JOINED_WORKSPACE, id: 12, slug: "acme-2" }]),
          ),
        ),
      );
      signInAccount(5, "ayse");
      const { client } = renderWithQuery(<InviteAcceptPanel initialToken={TOKEN} />);

      await userEvent.setup().click(await screen.findByRole("button", { name: "Daveti kabul et" }));

      const open = await screen.findByRole("link", { name: "Panele git" });
      // The list is there before the assertion: a link chosen too early would also say /dashboard.
      await waitFor(() =>
        expect(client.getQueryState(workspaceKeys.list("5"))?.status).toBe("success"),
      );
      expect(open).toHaveAttribute("href", "/dashboard");
    });

    it('lets a wrong-account person leave with "not now": the invitation is dropped', async () => {
      servePreview({ account_exists: true });
      serveAccept(() =>
        HttpResponse.json(fail("INVITATION_EMAIL_MISMATCH", "English"), { status: 403 }),
      );
      signInAccount(5, "ayse");
      savePendingInvite(TOKEN);
      renderWithQuery(<InviteAcceptPanel />);
      const user = userEvent.setup();

      await user.click(await screen.findByRole("button", { name: "Daveti kabul et" }));
      await screen.findByRole("heading", { name: "Bu davet başka bir hesap için" });
      await user.click(screen.getByRole("button", { name: "Şimdi değil" }));

      expect(readPendingInvite()).toBeNull();
      expect(replace).toHaveBeenCalledWith("/dashboard");
    });

    it('lets a company-managed account leave with "not now": the invitation is dropped', async () => {
      servePreview({ account_exists: true });
      serveAccept(() => HttpResponse.json(fail("ACCOUNT_MANAGED", "English"), { status: 409 }));
      signInAccount(5, "staff.one");
      savePendingInvite(TOKEN);
      renderWithQuery(<InviteAcceptPanel />);
      const user = userEvent.setup();

      await user.click(await screen.findByRole("button", { name: "Daveti kabul et" }));
      await screen.findByRole("heading", { name: "Bu hesap katılamaz" });
      await user.click(screen.getByRole("button", { name: "Şimdi değil" }));

      expect(readPendingInvite()).toBeNull();
      expect(replace).toHaveBeenCalledWith("/dashboard");
    });

    it("stays on the button with a reason when the limit is hit, and allows another try", async () => {
      servePreview({ account_exists: true });
      let calls = 0;
      serveAccept(() =>
        ++calls === 1
          ? HttpResponse.json(fail("RATE_LIMITED", "English"), {
              status: 429,
              headers: { "Retry-After": "30" },
            })
          : HttpResponse.json(ok(JOINED_WORKSPACE)),
      );
      signInAccount(5, "ayse");
      savePendingInvite(TOKEN);
      renderWithQuery(<InviteAcceptPanel />);
      const user = userEvent.setup();

      await user.click(await screen.findByRole("button", { name: "Daveti kabul et" }));
      expect(await screen.findByRole("alert")).toHaveTextContent(/30 saniye/);
      expect(readPendingInvite()).toBe(TOKEN);

      await user.click(screen.getByRole("button", { name: "Daveti kabul et" }));
      expect(await screen.findByRole("heading", { name: /katıldın/ })).toBeInTheDocument();
    });
  });
});
