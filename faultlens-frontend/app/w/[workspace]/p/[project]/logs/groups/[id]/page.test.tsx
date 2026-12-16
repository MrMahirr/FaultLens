import { screen, within } from "@/test/rtl";
import { http, HttpResponse } from "msw";
import { Suspense } from "react";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { API, ok, server } from "@/test/msw/server";
import { renderWithQuery, signInAs } from "@/test/utils";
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

describe("LogGroupPage timeline", () => {
  beforeEach(() => {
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
    renderWithQuery(
      <Suspense fallback={null}>
        <LogGroupPage params={params} />
      </Suspense>,
    );

    const first = (await screen.findByText("bora")).closest("li") as HTMLElement;
    const items = within(first.parentElement as HTMLElement).getAllByRole("listitem");
    expect(items).toHaveLength(2);
    expect(items[0]).toHaveTextContent("bora");
    const deleted = within(items[1]).getByText("Silinmiş kullanıcı", { selector: "span" });
    expect(deleted).toHaveAttribute("data-deleted-user", "true");
    expect(items[1]).not.toHaveTextContent("?");
  });
});
