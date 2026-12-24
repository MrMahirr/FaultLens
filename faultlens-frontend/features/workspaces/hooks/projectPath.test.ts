import { describe, expect, it } from "vitest";
import {
  buildProjectPath,
  projectPath,
  safeDecodeURIComponent,
  stripProjectPrefix,
} from "./projectPath";

describe("safeDecodeURIComponent", () => {
  it("decodes valid escapes", () => {
    expect(safeDecodeURIComponent("my%20team")).toBe("my team");
  });

  it("returns a malformed segment as-is instead of throwing", () => {
    expect(() => safeDecodeURIComponent("100%")).not.toThrow();
    expect(safeDecodeURIComponent("100%")).toBe("100%");
    expect(safeDecodeURIComponent("%E0%A4%A")).toBe("%E0%A4%A");
  });
});

describe("stripProjectPrefix", () => {
  it("splits a project address into slugs and section", () => {
    expect(stripProjectPrefix("/w/acme/p/api/logs/12")).toEqual({
      workspaceSlug: "acme",
      projectSlug: "api",
      sectionPath: "/logs/12",
    });
    expect(stripProjectPrefix("/w/acme/p/api").sectionPath).toBe("/dashboard");
  });

  it("survives a stray percent sign in a slug", () => {
    expect(stripProjectPrefix("/w/acme%/p/%zz/logs")).toEqual({
      workspaceSlug: "acme%",
      projectSlug: "%zz",
      sectionPath: "/logs",
    });
  });

  it("leaves other addresses alone", () => {
    expect(stripProjectPrefix("/settings")).toEqual({
      workspaceSlug: null,
      projectSlug: null,
      sectionPath: "/settings",
    });
  });
});

describe("projectPath", () => {
  it("prefixes the given project and falls back to the plain path without one", () => {
    const location = { workspaceSlug: "acme", projectSlug: "api" };
    expect(projectPath("logs", location)).toBe("/w/acme/p/api/logs");
    expect(projectPath("/logs", null)).toBe("/logs");
    expect(buildProjectPath("a b", "c", "/")).toBe("/w/a%20b/p/c/dashboard");
  });
});
