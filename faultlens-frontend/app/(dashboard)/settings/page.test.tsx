import { http, HttpResponse } from "msw";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { screen, waitFor } from "@/test/rtl";
import { API, ok, server } from "@/test/msw/server";
import { renderWithQuery, signInAs } from "@/test/utils";
import { clearLastUsedProject, setLastUsedProject } from "@/features/workspaces/hooks/lastProject";
import SettingsPage from "./page";

const replace = vi.fn();
let search = "";

vi.mock("next/navigation", () => ({
  useRouter: () => ({ replace, push: vi.fn() }),
  usePathname: () => "/settings",
  useSearchParams: () => new URLSearchParams(search),
}));
// The tabs' content is not under test.
vi.mock("@/features/settings/components/AppearanceSettings", () => ({
  AppearanceSettings: () => <p>appearance tab</p>,
}));
vi.mock("@/features/settings/components/AccountSettings", () => ({ AccountSettings: () => null }));
vi.mock("@/features/settings/components/NotificationSettings", () => ({
  NotificationSettings: () => null,
}));
vi.mock("@/features/settings/components/SystemSettings", () => ({ SystemSettings: () => null }));
vi.mock("@/features/settings/components/UserManagement", () => ({ UserManagement: () => null }));

describe("SettingsPage", () => {
  beforeEach(() => {
    replace.mockReset();
    clearLastUsedProject();
    signInAs("ADMIN", "alice");
    server.use(
      http.get(`${API}/workspaces`, () =>
        HttpResponse.json(
          ok([
            {
              id: 10,
              slug: "acme",
              name: "Acme",
              type: "COMPANY",
              role: "OWNER",
              projects: [{ id: 101, slug: "api", name: "API", role: "ADMIN" }],
            },
          ]),
        ),
      ),
    );
  });

  it("has no API keys tab any more: keys belong to a project", () => {
    search = "";
    renderWithQuery(<SettingsPage />);

    expect(screen.getByText("appearance tab")).toBeInTheDocument();
    expect(screen.queryByRole("link", { name: /API anahtarları/ })).not.toBeInTheDocument();
  });

  it("sends an old ?tab=apiKeys link to the project's API keys page", async () => {
    search = "tab=apiKeys";
    setLastUsedProject({ workspaceSlug: "acme", projectSlug: "api" });

    renderWithQuery(<SettingsPage />);

    await waitFor(() => expect(replace).toHaveBeenCalledWith("/w/acme/p/api/api-keys"));
  });
});
