import { describe, expect, it } from "vitest";
import { sameAccess, withoutVanishedProjects } from "./projectAccess";

describe("sameAccess", () => {
  it("ignores the order", () => {
    expect(
      sameAccess(
        [
          { projectId: 1, role: "VIEWER" },
          { projectId: 2, role: "EDITOR" },
        ],
        [
          { projectId: 2, role: "EDITOR" },
          { projectId: 1, role: "VIEWER" },
        ],
      ),
    ).toBe(true);
  });

  it("sees a changed role or a different set", () => {
    expect(sameAccess([{ projectId: 1, role: "VIEWER" }], [{ projectId: 1, role: "EDITOR" }])).toBe(
      false,
    );
    expect(sameAccess([{ projectId: 1, role: "VIEWER" }], [])).toBe(false);
  });
});

describe("withoutVanishedProjects", () => {
  const roles = [
    { projectId: 1, role: "VIEWER" as const },
    { projectId: 2, role: "EDITOR" as const },
    { projectId: 9, role: "EDITOR" as const },
  ];

  it("drops the entries of a project that was listed and is gone", () => {
    expect(withoutVanishedProjects(roles, [{ id: 2 }], new Set([1, 2]))).toEqual([
      { projectId: 2, role: "EDITOR" },
      { projectId: 9, role: "EDITOR" },
    ]);
  });

  it("keeps the entries of a project the list never showed", () => {
    expect(withoutVanishedProjects(roles, [], new Set())).toEqual(roles);
  });
});
