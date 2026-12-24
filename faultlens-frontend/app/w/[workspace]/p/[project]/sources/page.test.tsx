import { screen } from "@/test/rtl";
import userEvent from "@testing-library/user-event";
import { http, HttpResponse } from "msw";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { useAuthStore } from "@/features/auth/store/auth.store";
import { MESSAGES } from "@/messages";
import { API, ok, server } from "@/test/msw/server";
import { renderInProject, signInAs } from "@/test/utils";
import SourcesPage from "./page";

vi.mock("next/navigation", () => ({
  usePathname: () => "/w/acme/p/api/sources",
}));

const originalMatchMedia = window.matchMedia;

describe("SourcesPage", () => {
  beforeEach(() => {
    window.matchMedia = vi.fn().mockImplementation((query: string) => ({
      matches: true,
      media: query,
      addEventListener: vi.fn(),
      removeEventListener: vi.fn(),
    }));
    server.use(
      http.get(`${API}/sources`, () => HttpResponse.json(ok([]))),
      http.get(`${API}/workspaces`, () => HttpResponse.json(ok([]))),
    );
  });

  afterEach(() => {
    window.matchMedia = originalMatchMedia;
    sessionStorage.clear();
    useAuthStore.setState({ token: null, user: null });
  });

  it("shows the source-choose help button even to a viewer without edit rights", async () => {
    signInAs("VIEWER");
    const user = userEvent.setup();
    renderInProject(<SourcesPage />, "VIEWER");

    expect(await screen.findByText(MESSAGES.tr.sources.emptyTitle)).toBeInTheDocument();
    expect(screen.queryByRole("button", { name: MESSAGES.tr.sources.add })).not.toBeInTheDocument();

    const topic = MESSAGES.tr.help.topics["source-choose"];
    const helpButton = screen.getByRole("button", { name: `Yardım: ${topic.title}` });
    await user.click(helpButton);

    expect(screen.getByRole("dialog", { name: topic.title })).toBeInTheDocument();
    expect(screen.getByRole("note")).toHaveTextContent(MESSAGES.tr.help.ui.roleNotice.edit);
  });
});
