import { screen } from "@/test/rtl";
import { http, HttpResponse } from "msw";
import { beforeEach, describe, expect, it } from "vitest";
import { API, ok, server } from "@/test/msw/server";
import { renderWithQuery, signInAs } from "@/test/utils";
import { GroupAssignee } from "./GroupAssignee";

describe("GroupAssignee", () => {
  beforeEach(() => {
    server.use(
      http.get(`${API}/logs/groups/assignees`, () => HttpResponse.json(ok([{ username: "ayse" }]))),
    );
  });

  it("shows the muted deleted-user label to a viewer", () => {
    signInAs("VIEWER", "vera");
    renderWithQuery(<GroupAssignee group={{ id: 1, assignee: null, assigneeDeleted: true }} />);

    expect(screen.getByText("Silinmiş kullanıcı")).toHaveAttribute("data-deleted-user", "true");
  });

  it("shows the live assignee name to a viewer", () => {
    signInAs("VIEWER", "vera");
    renderWithQuery(<GroupAssignee group={{ id: 1, assignee: "ayse" }} />);

    expect(screen.getByText("ayse")).toBeInTheDocument();
    expect(screen.queryByText("Silinmiş kullanıcı")).toBeNull();
  });

  it("keeps the deleted-user label visible and selected for an editor", () => {
    signInAs("EDITOR", "eda");
    renderWithQuery(<GroupAssignee group={{ id: 1, assignee: null, assigneeDeleted: true }} />);

    expect(screen.getByRole("combobox")).toHaveDisplayValue("Silinmiş kullanıcı");
    expect(screen.getAllByText("Silinmiş kullanıcı")).toHaveLength(1);
  });
});
