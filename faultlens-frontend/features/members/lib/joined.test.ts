import { describe, expect, it } from "vitest";
import { workspace } from "../testing/fixtures";
import type { InvitationPreview } from "../types/member.types";
import { findJoinedWorkspace, findUniqueWorkspace, joinedWorkspacePath } from "./joined";

const preview: InvitationPreview = {
  workspaceName: "Acme Corp",
  workspaceType: "COMPANY",
  inviterUsername: "alice",
  emailMasked: "n***@acme.com",
  role: "MEMBER",
  expiresAt: "2026-12-08T09:00:00Z",
  accountExists: false,
};

describe("findJoinedWorkspace", () => {
  it("finds the workspace the invitation named", () => {
    const other = workspace({ id: 1, name: "Other", slug: "other" });
    const acme = workspace();
    expect(findJoinedWorkspace([other, acme], preview)).toBe(acme);
  });

  it("falls back to the first one of a new account", () => {
    const other = workspace({ id: 1, name: "Other", slug: "other" });
    expect(findJoinedWorkspace([other], preview)).toBe(other);
    expect(findJoinedWorkspace([], preview)).toBeNull();
  });
});

describe("findUniqueWorkspace", () => {
  it("finds a workspace only when exactly one matches name and type", () => {
    const acme = workspace();
    expect(
      findUniqueWorkspace([workspace({ id: 1, name: "Other" }), acme], "Acme Corp", "COMPANY"),
    ).toBe(acme);
  });

  it("answers nothing when two match, or none", () => {
    const first = workspace({ id: 1, slug: "acme" });
    const second = workspace({ id: 2, slug: "acme-2" });
    expect(findUniqueWorkspace([first, second], "Acme Corp", "COMPANY")).toBeNull();
    expect(findUniqueWorkspace([first], "Nope", "COMPANY")).toBeNull();
  });

  it("does not take a workspace of the same name but another type", () => {
    expect(
      findUniqueWorkspace([workspace({ type: "PERSONAL" })], "Acme Corp", "COMPANY"),
    ).toBeNull();
  });
});

describe("joinedWorkspacePath", () => {
  it("opens the first project", () => {
    expect(joinedWorkspacePath(workspace())).toBe("/w/acme/p/api/dashboard");
  });

  it("opens the workspace page when the member has no project yet", () => {
    expect(joinedWorkspacePath(workspace({ projects: [] }))).toBe("/w/acme");
  });
});
