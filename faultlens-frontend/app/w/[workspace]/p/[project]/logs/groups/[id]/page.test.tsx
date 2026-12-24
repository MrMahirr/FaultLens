import { screen, within } from "@/test/rtl";
import userEvent from "@testing-library/user-event";
import { http, HttpResponse } from "msw";
import { Suspense } from "react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { useAuthStore } from "@/features/auth/store/auth.store";
import { MESSAGES } from "@/messages";
import { API, ok, server } from "@/test/msw/server";
import { renderInProject, signInAs } from "@/test/utils";
import LogGroupPage from "./page";

vi.mock("next/navigation", () => ({
  useRouter: () => ({ replace: vi.fn(), push: vi.fn() }),
  usePathname: () => "/logs/groups/7",
  useSearchParams: () => new URLSearchParams(),
}));

const group = {
  id: 7,
  fingerprint: "abc",
  first_message: "pool exhausted",
  severity: "ERROR",
  count: 3,
  first_seen_at: "2026-11-01T10:00:00Z",
  last_seen_at: "2026-11-08T10:00:00Z",
  source_id: 1,
  status: "UNRESOLVED",
  resolved_at: null,
  resolved_by: null,
  ignore_until: null,
  regressed_at: null,
  regression_count: 0,
  assignee: null,
  assignee_deleted: true,
  assigned_at: null,
  merged_into_id: null,
  merged_at: null,
};

const event = (overrides: Record<string, unknown>) => ({
  id: 1,
  group_id: 7,
  type: "ASSIGNED",
  actor: "ayse",
  actor_deleted: false,
  assignee: null,
  assignee_deleted: false,
  created_at: "2026-11-02T10:00:00Z",
  ...overrides,
});

const originalMatchMedia = window.matchMedia;

describe("LogGroupPage timeline", () => {
  beforeEach(() => {
    window.matchMedia = vi.fn().mockImplementation((query: string) => ({
      matches: true,
      media: query,
      addEventListener: vi.fn(),
      removeEventListener: vi.fn(),
    }));
    signInAs("VIEWER", "ayse");
    server.use(
      http.get(`${API}/logs/groups/7`, () => HttpResponse.json(ok(group))),
      http.get(`${API}/logs/groups/7/comments`, () => HttpResponse.json(ok([]))),
      http.get(`${API}/logs`, () =>
        HttpResponse.json(
          ok({ content: [], page: 0, size: 20, total_elements: 0, total_pages: 0 }),
        ),
      ),
    );
  });

  afterEach(() => {
    window.matchMedia = originalMatchMedia;
    sessionStorage.clear();
    useAuthStore.setState({ token: null, user: null });
  });

  it("names an assignee in an ASSIGNED event, and mutes one whose account was deleted", async () => {
    server.use(
      http.get(`${API}/logs/groups/7/events`, () =>
        HttpResponse.json(
          ok([
            event({ id: 1, assignee: "bora" }),
            event({ id: 2, assignee: null, assignee_deleted: true }),
          ]),
        ),
      ),
    );
    // A promise React's `use()` can read synchronously (it honours a pre-set fulfilled status).
    const value = { id: "7" };
    const params = Object.assign(Promise.resolve(value), { status: "fulfilled", value });
    renderInProject(
      <Suspense fallback={null}>
        <LogGroupPage params={params} />
      </Suspense>,
      "VIEWER",
    );

    const first = (await screen.findByText("bora")).closest("li") as HTMLElement;
    const items = within(first.parentElement as HTMLElement).getAllByRole("listitem");
    expect(items).toHaveLength(2);
    expect(items[0]).toHaveTextContent("bora");
    const deleted = within(items[1]).getByText("Silinmiş kullanıcı", { selector: "span" });
    expect(deleted).toHaveAttribute("data-deleted-user", "true");
    expect(items[1]).not.toHaveTextContent("?");
  });

  it("shows the group-triage help button to a viewer without changing the h1 name", async () => {
    server.use(http.get(`${API}/logs/groups/7/events`, () => HttpResponse.json(ok([]))));
    const user = userEvent.setup();
    const value = { id: "7" };
    const params = Object.assign(Promise.resolve(value), { status: "fulfilled", value });
    renderInProject(
      <Suspense fallback={null}>
        <LogGroupPage params={params} />
      </Suspense>,
      "VIEWER",
    );

    const heading = await screen.findByRole("heading", { level: 1, name: group.first_message });
    expect(heading).toHaveAccessibleName(group.first_message);
    expect(screen.queryByRole("button", { name: "Çöz" })).not.toBeInTheDocument();
    expect(screen.queryByRole("button", { name: "Birleştir" })).not.toBeInTheDocument();

    const topic = MESSAGES.tr.help.topics["group-triage"];
    const helpButton = screen.getByRole("button", { name: `Yardım: ${topic.title}` });
    expect(heading).not.toContainElement(helpButton);

    await user.click(helpButton);
    const dialog = screen.getByRole("dialog", { name: topic.title });
    expect(within(dialog).getByRole("note")).toHaveTextContent(MESSAGES.tr.help.ui.roleNotice.edit);
  });
});
