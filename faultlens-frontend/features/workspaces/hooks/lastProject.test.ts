import { beforeEach, describe, expect, it } from "vitest";
import { clearLastUsedProject, resolveRedirectProject, setLastUsedProject } from "./lastProject";
import type { Workspace } from "../types/workspace.types";

function workspace(
  slug: string,
  projects: Array<[string, "ADMIN" | "EDITOR" | "VIEWER"]>,
): Workspace {
  return {
    id: slug.length,
    slug,
    name: slug,
    type: "COMPANY",
    role: "MEMBER",
    managed: false,
    allowHostSources: true,
    projects: projects.map(([projectSlug, role], index) => ({
      id: index + 1,
      slug: projectSlug,
      name: projectSlug,
      role,
    })),
  };
}

describe("resolveRedirectProject", () => {
  beforeEach(() => clearLastUsedProject());

  const workspaces = [
    workspace("acme", [
      ["alpha", "VIEWER"],
      ["beta", "ADMIN"],
    ]),
    workspace("zeta", [["gamma", "ADMIN"]]),
  ];

  it("returns the last used project while the user still has access", () => {
    setLastUsedProject({ workspaceSlug: "acme", projectSlug: "alpha" });

    expect(resolveRedirectProject(workspaces)).toEqual({
      workspaceSlug: "acme",
      projectSlug: "alpha",
    });
  });

  it("falls back to the first project when the last one is gone", () => {
    setLastUsedProject({ workspaceSlug: "acme", projectSlug: "deleted" });

    expect(resolveRedirectProject(workspaces)).toEqual({
      workspaceSlug: "acme",
      projectSlug: "alpha",
    });
  });

  describe("preferring a role", () => {
    it("passes over a last used project where the user holds another role", () => {
      setLastUsedProject({ workspaceSlug: "acme", projectSlug: "alpha" });

      expect(resolveRedirectProject(workspaces, { preferRole: "ADMIN" })).toEqual({
        workspaceSlug: "acme",
        projectSlug: "beta",
      });
    });

    it("keeps the last used project when it qualifies", () => {
      setLastUsedProject({ workspaceSlug: "zeta", projectSlug: "gamma" });

      expect(resolveRedirectProject(workspaces, { preferRole: "ADMIN" })).toEqual({
        workspaceSlug: "zeta",
        projectSlug: "gamma",
      });
    });

    it("still opens somewhere when no project has the role", () => {
      const viewerOnly = [workspace("acme", [["alpha", "VIEWER"]])];
      setLastUsedProject({ workspaceSlug: "acme", projectSlug: "alpha" });

      expect(resolveRedirectProject(viewerOnly, { preferRole: "ADMIN" })).toEqual({
        workspaceSlug: "acme",
        projectSlug: "alpha",
      });
    });
  });
});
