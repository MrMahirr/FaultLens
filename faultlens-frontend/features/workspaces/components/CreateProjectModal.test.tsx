import userEvent from "@testing-library/user-event";
import { http, HttpResponse } from "msw";
import toast from "react-hot-toast";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { screen, waitFor } from "@/test/rtl";
import { API, fail, ok, server } from "@/test/msw/server";
import { renderWithQuery, signInAs } from "@/test/utils";
import { CreateProjectModal } from "./CreateProjectModal";
import type { Workspace } from "../types/workspace.types";

const push = vi.fn();
vi.mock("next/navigation", () => ({
  useRouter: () => ({ push, replace: vi.fn() }),
  usePathname: () => "/w/acme/p/api/dashboard",
  useSearchParams: () => new URLSearchParams(),
}));

const workspace: Workspace = {
  id: 10,
  slug: "acme",
  name: "Acme Corp",
  type: "COMPANY",
  role: "OWNER",
  managed: false,
  allowHostSources: true,
  projects: [{ id: 101, slug: "api", name: "API", role: "ADMIN" }],
};

/** Captures the body of POST /workspaces/10/projects. */
function captureCreate(response: () => Response) {
  const bodies: unknown[] = [];
  server.use(
    http.post(`${API}/workspaces/10/projects`, async ({ request }) => {
      bodies.push(await request.json());
      return response();
    }),
    http.get(`${API}/workspaces`, () => HttpResponse.json(ok([]))),
  );
  return bodies;
}

function renderModal(onClose = vi.fn()) {
  renderWithQuery(<CreateProjectModal workspace={workspace} isOpen onClose={onClose} />);
  return { onClose, user: userEvent.setup() };
}

describe("CreateProjectModal", () => {
  beforeEach(() => {
    push.mockReset();
    signInAs("ADMIN", "alice");
  });

  it("makes the slug from the name until the user types one", async () => {
    const { user } = renderModal();
    const name = screen.getByLabelText("Proje adı");
    const slug = screen.getByLabelText("Kısa ad (slug)");

    await user.type(name, "Ödeme Servisi");
    expect(slug).toHaveValue("odeme-servisi");
    expect(screen.getByText("Adres: /w/acme/p/odeme-servisi")).toBeInTheDocument();

    await user.tripleClick(slug);
    await user.keyboard("payments");
    await user.type(name, " 2");
    expect(slug).toHaveValue("payments");
  });

  it("refills the slug from the name and keeps following when cleared", async () => {
    const { user } = renderModal();
    const name = screen.getByLabelText("Proje adı");
    const slug = screen.getByLabelText("Kısa ad (slug)");

    await user.type(name, "Ödeme Servisi");
    expect(slug).toHaveValue("odeme-servisi");

    await user.clear(slug);
    expect(slug).toHaveValue("odeme-servisi");

    await user.type(name, " 2");
    expect(slug).toHaveValue("odeme-servisi-2");

    await user.tripleClick(slug);
    await user.keyboard("payments");
    expect(slug).toHaveValue("payments");

    await user.clear(slug);
    expect(slug).toHaveValue("odeme-servisi-2");

    await user.type(name, " v3");
    expect(slug).toHaveValue("odeme-servisi-2-v3");
  });

  it("asks for a name before sending anything", async () => {
    const bodies = captureCreate(() => HttpResponse.json(ok({}), { status: 201 }));
    const { user } = renderModal();

    await user.click(screen.getByRole("button", { name: "Projeyi oluştur" }));

    expect(await screen.findByText("Bu alan gereklidir")).toBeInTheDocument();
    expect(bodies).toEqual([]);
  });

  it.each([
    ["ab", "Kısa ad 3-40 karakter olmalı"],
    ["Has Space", "Kısa ad 3-40 karakter olmalı"],
    ["login", "Bu kısa ad uygulama için ayrılmış"],
    ["platform", "Bu kısa ad uygulama için ayrılmış"],
  ])("refuses the slug %j without a request", async (typed, message) => {
    const bodies = captureCreate(() => HttpResponse.json(ok({}), { status: 201 }));
    const { user } = renderModal();

    await user.type(screen.getByLabelText("Proje adı"), "Payments");
    const slug = screen.getByLabelText("Kısa ad (slug)");
    await user.tripleClick(slug);
    await user.keyboard(typed);
    await user.click(screen.getByRole("button", { name: "Projeyi oluştur" }));

    expect(await screen.findByText(new RegExp(message))).toBeInTheDocument();
    expect(slug).toHaveAttribute("aria-invalid", "true");
    expect(bodies).toEqual([]);
  });

  it("creates the project and opens it", async () => {
    const bodies = captureCreate(() =>
      HttpResponse.json(ok({ id: 103, slug: "payments", name: "Payments", role: "ADMIN" }), {
        status: 201,
      }),
    );
    const { user, onClose } = renderModal();

    await user.type(screen.getByLabelText("Proje adı"), "Payments");
    await user.click(screen.getByRole("button", { name: "Projeyi oluştur" }));

    await waitFor(() => expect(push).toHaveBeenCalledWith("/w/acme/p/payments/dashboard"));
    expect(bodies).toEqual([{ name: "Payments", slug: "payments" }]);
    expect(onClose).toHaveBeenCalled();
  });

  it("offers the free slug the server suggests when the slug is taken", async () => {
    let attempt = 0;
    const bodies: unknown[] = [];
    server.use(
      http.post(`${API}/workspaces/10/projects`, async ({ request }) => {
        bodies.push(await request.json());
        attempt += 1;
        if (attempt === 1) {
          return HttpResponse.json(
            {
              success: false,
              error: { ...fail("SLUG_TAKEN", "taken").error, suggestion: "payments-2" },
            },
            { status: 409 },
          );
        }
        return HttpResponse.json(
          ok({ id: 104, slug: "payments-2", name: "Payments", role: "ADMIN" }),
          { status: 201 },
        );
      }),
      http.get(`${API}/workspaces`, () => HttpResponse.json(ok([]))),
    );
    const { user } = renderModal();

    await user.type(screen.getByLabelText("Proje adı"), "Payments");
    await user.click(screen.getByRole("button", { name: "Projeyi oluştur" }));

    expect(await screen.findByText(/“payments” kısa adı kullanımda/)).toBeInTheDocument();
    // The refusal moves focus to the field, and the suggestion is announced and tied to it.
    expect(screen.getByLabelText("Kısa ad (slug)")).toHaveFocus();
    expect(screen.getByLabelText("Kısa ad (slug)")).toHaveAccessibleDescription(
      /kullanımda.*Önerilen kısa ad: payments-2/s,
    );
    await user.click(screen.getByRole("button", { name: "payments-2 kısa adını kullan" }));
    expect(screen.getByLabelText("Kısa ad (slug)")).toHaveValue("payments-2");

    await user.click(screen.getByRole("button", { name: "Projeyi oluştur" }));

    await waitFor(() => expect(push).toHaveBeenCalledWith("/w/acme/p/payments-2/dashboard"));
    expect(bodies).toEqual([
      { name: "Payments", slug: "payments" },
      { name: "Payments", slug: "payments-2" },
    ]);
  });

  it("reports any other failure and keeps the form", async () => {
    captureCreate(() =>
      HttpResponse.json(fail("WORKSPACE_NOT_FOUND", "Workspace not found"), { status: 404 }),
    );
    const { user, onClose } = renderModal();

    await user.type(screen.getByLabelText("Proje adı"), "Payments");
    await user.click(screen.getByRole("button", { name: "Projeyi oluştur" }));

    await waitFor(() => expect(screen.getByLabelText("Proje adı")).toHaveValue("Payments"));
    expect(onClose).not.toHaveBeenCalled();
    expect(push).not.toHaveBeenCalled();
  });

  it("says the project limit is reached (QUOTA_EXCEEDED) and stays open", async () => {
    const error = vi.spyOn(toast, "error").mockImplementation(() => "");
    captureCreate(() =>
      HttpResponse.json(fail("QUOTA_EXCEEDED", "English server text"), { status: 409 }),
    );
    const { user, onClose } = renderModal();

    await user.type(screen.getByLabelText("Proje adı"), "Payments");
    await user.click(screen.getByRole("button", { name: "Projeyi oluştur" }));

    await waitFor(() =>
      expect(error).toHaveBeenCalledWith(expect.stringContaining("proje limitine ulaştı")),
    );
    expect(onClose).not.toHaveBeenCalled();
  });
});
