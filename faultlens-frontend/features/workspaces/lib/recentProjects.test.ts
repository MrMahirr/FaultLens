import { beforeEach, describe, expect, it } from "vitest";
import { clearRecentProjects, getRecentProjects, pushRecentProject } from "./recentProjects";

const api = { workspaceSlug: "acme", projectSlug: "api" };
const web = { workspaceSlug: "acme", projectSlug: "web" };

describe("recentProjects", () => {
  beforeEach(() => localStorage.clear());

  it("lists the newest first and moves a reopened project to the front", () => {
    pushRecentProject("1", api);
    pushRecentProject("1", web);
    pushRecentProject("1", api);

    expect(getRecentProjects("1")).toEqual([api, web]);
  });

  it("keeps at most five", () => {
    for (let n = 0; n < 8; n++) {
      pushRecentProject("1", { workspaceSlug: "acme", projectSlug: `project-${n}` });
    }

    const recent = getRecentProjects("1");
    expect(recent).toHaveLength(5);
    expect(recent[0].projectSlug).toBe("project-7");
  });

  it("is separate per user and can be cleared", () => {
    pushRecentProject("1", api);
    pushRecentProject("2", web);

    expect(getRecentProjects("1")).toEqual([api]);
    clearRecentProjects("1");
    expect(getRecentProjects("1")).toEqual([]);
    expect(getRecentProjects("2")).toEqual([web]);
  });

  it("ignores garbage in storage and a missing user", () => {
    localStorage.setItem("faultlens:recent-projects:1", "{not json");
    expect(getRecentProjects("1")).toEqual([]);
    localStorage.setItem(
      "faultlens:recent-projects:1",
      JSON.stringify([{ workspaceSlug: 3 }, api]),
    );
    expect(getRecentProjects("1")).toEqual([api]);
    expect(getRecentProjects(null)).toEqual([]);
  });
});
