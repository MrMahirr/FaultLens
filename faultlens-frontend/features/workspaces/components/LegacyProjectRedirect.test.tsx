import { http, HttpResponse } from "msw";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { screen } from "@/test/rtl";
import { API, ok, server } from "@/test/msw/server";
import { renderWithQuery, signInAs } from "@/test/utils";
import { clearLastUsedProject } from "../hooks/lastProject";
import { LegacyProjectRedirect } from "./LegacyProjectRedirect";

const replace = vi.fn();
vi.mock("next/navigation", () => ({
  useRouter: () => ({ push: vi.fn(), replace }),
  usePathname: () => "/dashboard",
  useSearchParams: () => new URLSearchParams(),
}));

describe("LegacyProjectRedirect without a project", () => {
  beforeEach(() => {
    replace.mockReset();
    clearLastUsedProject();
    signInAs("VIEWER", "bora");
  });

  it("explains it and leads to the workspace's own page, without redirecting", async () => {
    server.use(
      http.get(`${API}/workspaces`, () =>
        HttpResponse.json(
          ok([
            {
              id: 10,
              slug: "acme",
              name: "Acme Corp",
              type: "COMPANY",
              role: "MEMBER",
              projects: [],
            },
          ]),
        ),
      ),
    );
    renderWithQuery(<LegacyProjectRedirect />);

    expect(
      await screen.findByRole("heading", { name: "Erişilebilir proje yok" }),
    ).toBeInTheDocument();
    expect(screen.getByRole("link", { name: "Çalışma alanını aç" })).toHaveAttribute(
      "href",
      "/w/acme",
    );
    expect(replace).not.toHaveBeenCalled();
  });

  it("leads to the account page when there is no workspace at all", async () => {
    server.use(http.get(`${API}/workspaces`, () => HttpResponse.json(ok([]))));
    renderWithQuery(<LegacyProjectRedirect />);

    expect(await screen.findByRole("link", { name: "Hesap ayarlarına git" })).toHaveAttribute(
      "href",
      "/account",
    );
  });
});
