import userEvent from "@testing-library/user-event";
import { http, HttpResponse } from "msw";
import toast from "react-hot-toast";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { screen, waitFor } from "@/test/rtl";
import { API, fail, ok, server } from "@/test/msw/server";
import { renderWithQuery, signInAs } from "@/test/utils";
import { DeletedWorkspacesSection } from "./DeletedWorkspacesSection";

const deletedWire = [
  {
    id: 42,
    slug: "acme-co",
    name: "Acme Co",
    type: "COMPANY",
    deleted_at: "2026-12-01T10:00:00Z",
    purge_after: "2026-12-31T10:00:00Z",
  },
];

describe("DeletedWorkspacesSection", () => {
  beforeEach(() => {
    signInAs("ADMIN", "alice");
    vi.spyOn(toast, "success").mockImplementation(() => "");
    vi.spyOn(toast, "error").mockImplementation(() => "");
    server.use(
      http.get(`${API}/auth/config`, () =>
        HttpResponse.json(
          ok({
            registration_enabled: true,
            google_enabled: false,
            password_reset_enabled: true,
            workspace_restore_days: 30,
          }),
        ),
      ),
    );
  });

  it("lists deleted workspaces with their purge date and restores on click", async () => {
    let restored = false;
    server.use(
      http.get(`${API}/workspaces/deleted`, () =>
        HttpResponse.json(ok(restored ? [] : deletedWire)),
      ),
      http.get(`${API}/workspaces`, () => HttpResponse.json(ok([]))),
      http.post(`${API}/workspaces/42/restore`, () => {
        restored = true;
        return HttpResponse.json(
          ok({
            id: 42,
            slug: "acme-co",
            name: "Acme Co",
            type: "COMPANY",
            role: "OWNER",
            managed: false,
            allow_host_sources: false,
            projects: [{ id: 501, slug: "default", name: "Default", role: "ADMIN" }],
          }),
        );
      }),
    );
    const user = userEvent.setup();
    renderWithQuery(<DeletedWorkspacesSection />);

    expect(await screen.findByText("Acme Co")).toBeInTheDocument();
    expect(screen.getByText("acme-co")).toBeInTheDocument();
    expect(screen.getByText(/kalıcı olarak silinir/)).toBeInTheDocument();

    await user.click(screen.getByRole("button", { name: "Acme Co çalışma alanını geri yükle" }));

    await waitFor(() =>
      expect(toast.success).toHaveBeenCalledWith(expect.stringContaining("Acme Co")),
    );
    expect(screen.getByRole("link", { name: "Çalışma alanını aç" })).toHaveAttribute(
      "href",
      "/w/acme-co/settings",
    );
    expect(await screen.findByText("Silinen çalışma alanı yok")).toBeInTheDocument();
  });

  it("shows empty state with the configured restore window when there are no deleted workspaces", async () => {
    server.use(
      http.get(`${API}/workspaces/deleted`, () => HttpResponse.json(ok([]))),
      http.get(`${API}/auth/config`, () =>
        HttpResponse.json(
          ok({
            registration_enabled: true,
            google_enabled: false,
            password_reset_enabled: true,
            workspace_restore_days: 14,
          }),
        ),
      ),
    );
    renderWithQuery(<DeletedWorkspacesSection />);

    expect(await screen.findByText("Silinen çalışma alanı yok")).toBeInTheDocument();
    expect(await screen.findByText(/14 günlük bekleme süresi boyunca/)).toBeInTheDocument();
  });

  it("handles 404 (restore window passed) with a clear message and refreshes the list", async () => {
    let listCalls = 0;
    server.use(
      http.get(`${API}/workspaces/deleted`, () => {
        listCalls += 1;
        return HttpResponse.json(ok(listCalls === 1 ? deletedWire : []));
      }),
      http.post(`${API}/workspaces/42/restore`, () =>
        HttpResponse.json(fail("WORKSPACE_NOT_FOUND", "not found"), { status: 404 }),
      ),
    );
    const user = userEvent.setup();
    renderWithQuery(<DeletedWorkspacesSection />);

    await user.click(
      await screen.findByRole("button", { name: "Acme Co çalışma alanını geri yükle" }),
    );

    expect(await screen.findByRole("alert")).toHaveTextContent(/geri yükleme süresi dolduğu/);
    await waitFor(() => expect(listCalls).toBeGreaterThanOrEqual(2));
  });

  it("handles 409 CONCURRENT_CHANGE with a clear message and allows retrying", async () => {
    let attempts = 0;
    server.use(
      http.get(`${API}/workspaces/deleted`, () =>
        HttpResponse.json(ok(attempts >= 2 ? [] : deletedWire)),
      ),
      http.get(`${API}/workspaces`, () => HttpResponse.json(ok([]))),
      http.post(`${API}/workspaces/42/restore`, () => {
        attempts += 1;
        if (attempts === 1) {
          return HttpResponse.json(fail("CONCURRENT_CHANGE", "locked"), { status: 409 });
        }
        return HttpResponse.json(
          ok({
            id: 42,
            slug: "acme-co",
            name: "Acme Co",
            type: "COMPANY",
            role: "OWNER",
            managed: false,
            allow_host_sources: false,
            projects: [],
          }),
        );
      }),
    );
    const user = userEvent.setup();
    renderWithQuery(<DeletedWorkspacesSection />);

    await user.click(
      await screen.findByRole("button", { name: "Acme Co çalışma alanını geri yükle" }),
    );

    const alert = await screen.findByRole("alert");
    expect(alert).toHaveTextContent(/başka bir işlem tarafından güncelleniyor/);

    await user.click(screen.getByRole("button", { name: "Tekrar dene" }));

    await waitFor(() => expect(attempts).toBe(2));
    await waitFor(() =>
      expect(toast.success).toHaveBeenCalledWith(expect.stringContaining("Acme Co")),
    );
  });
});
