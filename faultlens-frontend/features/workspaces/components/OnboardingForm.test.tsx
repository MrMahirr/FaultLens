import { screen, waitFor } from "@/test/rtl";
import userEvent from "@testing-library/user-event";
import { http, HttpResponse } from "msw";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { useAuthStore } from "@/features/auth/store/auth.store";
import { API, fail, ok, server } from "@/test/msw/server";
import { renderWithQuery, signInAs } from "@/test/utils";
import { OnboardingForm } from "./OnboardingForm";

const replace = vi.fn();

vi.mock("next/navigation", () => ({
  useRouter: () => ({ replace }),
}));

const INITIAL_WORKSPACE = {
  id: 10,
  slug: "ayse-yilmaz",
  name: "ayse-yilmaz",
  type: "PERSONAL",
  role: "OWNER",
  projects: [{ id: 100, slug: "genel", name: "Genel", role: "ADMIN" }],
};

const INITIAL_PROFILE = {
  username: "ayse.yilmaz",
  email: "ayse@gmail.com",
  role: "VIEWER",
  email_verified: true,
};

function jwt(sub: string, username: string) {
  const payload = Buffer.from(
    JSON.stringify({ sub, username, roles: ["ROLE_VIEWER"], exp: 9_999_999_999 }),
  ).toString("base64url");
  return `e30.${payload}.sig`;
}

describe("OnboardingForm", () => {
  beforeEach(() => {
    replace.mockReset();
    signInAs("VIEWER", "ayse.yilmaz");
    server.use(
      http.get(`${API}/workspaces`, () => HttpResponse.json(ok([INITIAL_WORKSPACE]))),
      http.get(`${API}/auth/profile`, () => HttpResponse.json(ok(INITIAL_PROFILE))),
    );
  });

  it("prefills generated username, workspace, and default Genel project, and Skip goes straight to dashboard", async () => {
    let mutated = false;
    server.use(
      http.put(`${API}/auth/profile`, () => {
        mutated = true;
        return HttpResponse.json(ok({}));
      }),
      http.patch(`${API}/workspaces/10`, () => {
        mutated = true;
        return HttpResponse.json(ok(INITIAL_WORKSPACE));
      }),
      http.patch(`${API}/projects/100`, () => {
        mutated = true;
        return HttpResponse.json(ok(INITIAL_WORKSPACE.projects[0]));
      }),
    );

    const user = userEvent.setup();
    renderWithQuery(<OnboardingForm />);

    const usernameInput = await screen.findByLabelText("Kullanıcı adı");
    expect(usernameInput).toHaveValue("ayse.yilmaz");
    expect(screen.getByLabelText("Çalışma alanı adı")).toHaveValue("ayse-yilmaz");
    expect(screen.getByLabelText("Çalışma alanı kısa adı")).toHaveValue("ayse-yilmaz");
    expect(screen.getByLabelText("Proje adı")).toHaveValue("Genel");
    expect(screen.getByLabelText("Proje kısa adı")).toHaveValue("genel");

    await user.click(screen.getByRole("button", { name: "Atla" }));
    expect(replace).toHaveBeenCalledWith("/w/ayse-yilmaz/p/genel/dashboard");
    expect(mutated).toBe(false);
  });

  it("validates username against the same rules as RegisterForm", async () => {
    const user = userEvent.setup();
    renderWithQuery(<OnboardingForm />);

    const usernameInput = await screen.findByLabelText("Kullanıcı adı");
    await user.clear(usernameInput);
    await user.type(usernameInput, "admin");
    await user.click(screen.getByRole("button", { name: "Kaydet ve devam et" }));

    expect(await screen.findByText("Bu kullanıcı adı sistem için ayrılmış")).toBeInTheDocument();
    expect(replace).not.toHaveBeenCalled();

    await user.clear(usernameInput);
    await user.type(usernameInput, "_bad");
    await user.click(screen.getByRole("button", { name: "Kaydet ve devam et" }));

    expect(await screen.findByText(/Kullanıcı adı 3-50 karakter olmalı/)).toBeInTheDocument();
    expect(replace).not.toHaveBeenCalled();
  });

  it("updates username (without password), workspace, and project, then routes to the new dashboard URL", async () => {
    let profileBody: unknown;
    let workspaceBody: unknown;
    let projectBody: unknown;
    const freshToken = jwt("1", "ayse.dev");

    server.use(
      http.put(`${API}/auth/profile`, async ({ request }) => {
        profileBody = await request.json();
        return HttpResponse.json(
          ok({
            username: "ayse.dev",
            email: "ayse@gmail.com",
            role: "VIEWER",
            email_verified: true,
            token: freshToken,
            expires_at: "2026-12-30T00:00:00Z",
          }),
        );
      }),
      http.patch(`${API}/workspaces/10`, async ({ request }) => {
        workspaceBody = await request.json();
        return HttpResponse.json(
          ok({ ...INITIAL_WORKSPACE, name: "Acme Studio", slug: "acme-studio" }),
        );
      }),
      http.patch(`${API}/projects/100`, async ({ request }) => {
        projectBody = await request.json();
        return HttpResponse.json(
          ok({ id: 100, name: "Ödeme API", slug: "odeme-api", role: "ADMIN" }),
        );
      }),
    );

    const user = userEvent.setup();
    renderWithQuery(<OnboardingForm />);

    const usernameInput = await screen.findByLabelText("Kullanıcı adı");
    await user.clear(usernameInput);
    await user.type(usernameInput, "Ayse.Dev");

    const wsNameInput = screen.getByLabelText("Çalışma alanı adı");
    await user.clear(wsNameInput);
    await user.type(wsNameInput, "Acme Studio");
    expect(screen.getByLabelText("Çalışma alanı kısa adı")).toHaveValue("acme-studio");

    const projectNameInput = screen.getByLabelText("Proje adı");
    await user.clear(projectNameInput);
    await user.type(projectNameInput, "Ödeme API");
    expect(screen.getByLabelText("Proje kısa adı")).toHaveValue("odeme-api");

    await user.click(screen.getByRole("button", { name: "Kaydet ve devam et" }));

    await waitFor(() =>
      expect(replace).toHaveBeenCalledWith("/w/acme-studio/p/odeme-api/dashboard"),
    );
    expect(profileBody).toEqual({ username: "ayse.dev", email: "ayse@gmail.com" });
    expect(workspaceBody).toEqual({ name: "Acme Studio", slug: "acme-studio" });
    expect(projectBody).toEqual({ name: "Ödeme API", slug: "odeme-api" });
    expect(useAuthStore.getState().token).toBe(freshToken);
    expect(useAuthStore.getState().user?.username).toBe("ayse.dev");
  });

  it("offers one-click slug suggestion on SLUG_TAKEN and retries without re-sending saved steps", async () => {
    let workspaceCalls = 0;
    let projectCalls = 0;

    server.use(
      http.patch(`${API}/workspaces/10`, () => {
        workspaceCalls += 1;
        return HttpResponse.json(ok({ ...INITIAL_WORKSPACE, name: "Acme", slug: "acme" }));
      }),
      http.patch(`${API}/projects/100`, async ({ request }) => {
        projectCalls += 1;
        const body = (await request.json()) as { name?: string; slug?: string };
        if (projectCalls === 1) {
          return HttpResponse.json(
            {
              success: false,
              error: {
                code: "SLUG_TAKEN",
                message: "Slug taken",
                suggestion: "odeme-2",
                timestamp: "2026-12-16T00:00:00Z",
              },
            },
            { status: 409 },
          );
        }
        return HttpResponse.json(
          ok({ id: 100, name: body.name ?? "Ödeme", slug: body.slug ?? "odeme-2", role: "ADMIN" }),
        );
      }),
    );

    const user = userEvent.setup();
    renderWithQuery(<OnboardingForm />);

    const wsName = await screen.findByLabelText("Çalışma alanı adı");
    await user.clear(wsName);
    await user.type(wsName, "Acme");

    const projName = screen.getByLabelText("Proje adı");
    await user.clear(projName);
    await user.type(projName, "Ödeme");

    await user.click(screen.getByRole("button", { name: "Kaydet ve devam et" }));

    const suggestionBtn = await screen.findByRole("button", {
      name: /odeme-2 kısa adını kullan/i,
    });
    await user.click(suggestionBtn);
    await user.click(screen.getByRole("button", { name: "Kaydet ve devam et" }));

    await waitFor(() => expect(replace).toHaveBeenCalledWith("/w/acme/p/odeme-2/dashboard"));
    expect(workspaceCalls).toBe(1);
    expect(projectCalls).toBe(2);
  });

  it("binds 409 USERNAME_TAKEN directly to the username field", async () => {
    server.use(
      http.put(`${API}/auth/profile`, () =>
        HttpResponse.json(fail("USERNAME_TAKEN", "Taken"), { status: 409 }),
      ),
    );

    const user = userEvent.setup();
    renderWithQuery(<OnboardingForm />);

    const usernameInput = await screen.findByLabelText("Kullanıcı adı");
    await user.clear(usernameInput);
    await user.type(usernameInput, "taken.name");
    await user.click(screen.getByRole("button", { name: "Kaydet ve devam et" }));

    expect(await screen.findByText("Bu kullanıcı adı zaten kullanılıyor.")).toBeInTheDocument();
    expect(usernameInput).toHaveAttribute("aria-invalid", "true");
    expect(replace).not.toHaveBeenCalled();
  });

  it("does not silently rewrite an existing custom slug when editing the name", async () => {
    server.use(
      http.get(`${API}/workspaces`, () =>
        HttpResponse.json(
          ok([
            {
              ...INITIAL_WORKSPACE,
              name: "Ayşe Yılmaz",
              slug: "ayse-yilmaz-2",
            },
          ]),
        ),
      ),
    );

    const user = userEvent.setup();
    renderWithQuery(<OnboardingForm />);

    const wsName = await screen.findByLabelText("Çalışma alanı adı");
    const wsSlug = screen.getByLabelText("Çalışma alanı kısa adı");
    expect(wsSlug).toHaveValue("ayse-yilmaz-2");

    await user.clear(wsName);
    await user.type(wsName, "Acme Studio");
    expect(wsSlug).toHaveValue("ayse-yilmaz-2");

    // Once a matching slug is manually edited, subsequent name edits also leave it untouched.
    const projName = screen.getByLabelText("Proje adı");
    const projSlug = screen.getByLabelText("Proje kısa adı");
    await user.clear(projSlug);
    await user.type(projSlug, "payments");
    await user.clear(projName);
    await user.type(projName, "Ödeme API");
    expect(projSlug).toHaveValue("payments");
  });

  it("redirects to /dashboard when the user has multiple workspaces", async () => {
    server.use(
      http.get(`${API}/workspaces`, () =>
        HttpResponse.json(
          ok([
            INITIAL_WORKSPACE,
            {
              id: 20,
              slug: "acme",
              name: "Acme",
              type: "COMPANY",
              role: "MEMBER",
              projects: [{ id: 200, slug: "api", name: "API", role: "VIEWER" }],
            },
          ]),
        ),
      ),
    );

    renderWithQuery(<OnboardingForm />);

    await waitFor(() => expect(replace).toHaveBeenCalledWith("/dashboard"));
    expect(screen.queryByLabelText("Çalışma alanı adı")).not.toBeInTheDocument();
  });

  it("redirects to /dashboard when the only workspace is a COMPANY workspace or not owned", async () => {
    server.use(
      http.get(`${API}/workspaces`, () =>
        HttpResponse.json(ok([{ ...INITIAL_WORKSPACE, type: "COMPANY", role: "OWNER" }])),
      ),
    );

    const company = renderWithQuery(<OnboardingForm />);
    await waitFor(() => expect(replace).toHaveBeenCalledWith("/dashboard"));
    expect(screen.queryByLabelText("Çalışma alanı adı")).not.toBeInTheDocument();
    company.unmount();

    replace.mockReset();
    server.use(
      http.get(`${API}/workspaces`, () =>
        HttpResponse.json(ok([{ ...INITIAL_WORKSPACE, type: "PERSONAL", role: "ADMIN" }])),
      ),
    );

    renderWithQuery(<OnboardingForm />);
    await waitFor(() => expect(replace).toHaveBeenCalledWith("/dashboard"));
    expect(screen.queryByLabelText("Çalışma alanı adı")).not.toBeInTheDocument();
  });

  it("omits the username field and still allows saving workspace/project when profile query fails", async () => {
    let profileUpdated = false;
    let workspaceBody: unknown;
    server.use(
      http.get(`${API}/auth/profile`, () => HttpResponse.error()),
      http.put(`${API}/auth/profile`, () => {
        profileUpdated = true;
        return HttpResponse.json(ok({}));
      }),
      http.patch(`${API}/workspaces/10`, async ({ request }) => {
        workspaceBody = await request.json();
        return HttpResponse.json(ok({ ...INITIAL_WORKSPACE, name: "Studio", slug: "studio" }));
      }),
    );

    const user = userEvent.setup();
    renderWithQuery(<OnboardingForm />);

    const wsName = await screen.findByLabelText("Çalışma alanı adı");
    expect(screen.queryByLabelText("Kullanıcı adı")).not.toBeInTheDocument();
    expect(replace).not.toHaveBeenCalled();

    await user.clear(wsName);
    await user.type(wsName, "Studio");
    await user.click(screen.getByRole("button", { name: "Kaydet ve devam et" }));

    await waitFor(() => expect(replace).toHaveBeenCalledWith("/w/studio/p/genel/dashboard"));
    expect(profileUpdated).toBe(false);
    expect(workspaceBody).toEqual({ name: "Studio", slug: "studio" });
  });

  it("remounts with the profile username when profile query fails initially and later succeeds", async () => {
    let profileAttempts = 0;
    server.use(
      http.get(`${API}/auth/profile`, () => {
        profileAttempts += 1;
        if (profileAttempts === 1) return HttpResponse.error();
        return HttpResponse.json(ok(INITIAL_PROFILE));
      }),
    );

    const user = userEvent.setup();
    const { client } = renderWithQuery(<OnboardingForm />);

    await screen.findByLabelText("Çalışma alanı adı");
    expect(screen.queryByLabelText("Kullanıcı adı")).not.toBeInTheDocument();

    await client.refetchQueries();

    const usernameInput = await screen.findByLabelText("Kullanıcı adı");
    expect(usernameInput).toHaveValue("ayse.yilmaz");

    await user.click(screen.getByRole("button", { name: "Kaydet ve devam et" }));
    await waitFor(() => expect(replace).toHaveBeenCalledWith("/w/ayse-yilmaz/p/genel/dashboard"));
  });
});
