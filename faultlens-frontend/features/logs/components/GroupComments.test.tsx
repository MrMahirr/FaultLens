import { screen } from "@/test/rtl";
import { http, HttpResponse } from "msw";
import { beforeEach, describe, expect, it } from "vitest";
import { API, ok, server } from "@/test/msw/server";
import { renderWithQuery, signInAs } from "@/test/utils";
import { GroupComments } from "./GroupComments";

const comment = (overrides: Record<string, unknown>) => ({
  id: 1,
  group_id: 7,
  author: "ayse",
  author_deleted: false,
  body: "first",
  created_at: "2026-12-01T10:00:00Z",
  edited_at: null,
  ...overrides,
});

describe("GroupComments", () => {
  beforeEach(() => signInAs("EDITOR", "ayse"));

  it("labels a deleted author, never offers them as 'mine', and keeps other names", async () => {
    server.use(
      http.get(`${API}/logs/groups/7/comments`, () =>
        HttpResponse.json(
          ok([
            comment({ id: 1, author: null, author_deleted: true, body: "from a ghost" }),
            comment({ id: 2, author: "ayse", body: "mine" }),
          ]),
        ),
      ),
    );
    renderWithQuery(<GroupComments groupId={7} />);

    expect(await screen.findByText("from a ghost")).toBeInTheDocument();
    expect(screen.getByText("Silinmiş kullanıcı")).toHaveAttribute("data-deleted-user", "true");
    expect(screen.getByText("ayse")).toBeInTheDocument();
    // Only the live author's note carries edit/delete actions.
    expect(screen.getAllByRole("button", { name: /Düzenle/ })).toHaveLength(1);
  });
});
