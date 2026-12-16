import { describe, expect, it } from "vitest";
import { getBlockingWorkspaces, parseBlockingWorkspace } from "./workspaceDetails";

describe("parseBlockingWorkspace", () => {
  it("reads {slug, name} objects", () => {
    expect(parseBlockingWorkspace({ slug: "acme", name: "Acme Corp" })).toEqual({
      key: "acme",
      name: "Acme Corp",
      slug: "acme",
      settingsHref: "/w/acme/settings",
    });
  });

  it("treats a bare slug (current details) as both name and link", () => {
    expect(parseBlockingWorkspace("beta")).toMatchObject({
      name: "beta",
      slug: "beta",
      settingsHref: "/w/beta/settings",
    });
  });

  it("reads legacy 'Name (slug)' strings", () => {
    expect(parseBlockingWorkspace("Beta Team (beta)")).toMatchObject({
      name: "Beta Team",
      slug: "beta",
      settingsHref: "/w/beta/settings",
    });
  });

  it("keeps a plain name without a link, and falls back to the slug as name", () => {
    expect(parseBlockingWorkspace("Just a name")).toMatchObject({
      name: "Just a name",
      slug: null,
      settingsHref: null,
    });
    expect(parseBlockingWorkspace({ slug: "only-slug" })).toMatchObject({ name: "only-slug" });
  });

  it("drops entries it cannot read and encodes the slug in the link", () => {
    expect(parseBlockingWorkspace("  ")).toBeNull();
    expect(parseBlockingWorkspace(42)).toBeNull();
    expect(parseBlockingWorkspace(null)).toBeNull();
    expect(parseBlockingWorkspace({ slug: "a/b", name: "X" })?.settingsHref).toBe(
      "/w/a%2Fb/settings",
    );
  });
});

describe("getBlockingWorkspaces", () => {
  it("collects the readable entries of an API error", () => {
    const error = {
      response: {
        data: { error: { details: [{ slug: "a", name: "A" }, "B (b)", 7] } },
      },
    };
    expect(getBlockingWorkspaces(error).map((w) => w.slug)).toEqual(["a", "b"]);
    expect(getBlockingWorkspaces(new Error("x"))).toEqual([]);
  });

  it("prefers error.workspaces over slug-only details", () => {
    const error = {
      response: {
        data: {
          error: {
            code: "OWNERSHIP_TRANSFER_REQUIRED",
            details: ["acme", "beta"],
            workspaces: [
              { slug: "acme", name: "Acme Corp" },
              { slug: "beta", name: "Beta Team" },
            ],
          },
        },
      },
    };
    expect(getBlockingWorkspaces(error)).toMatchObject([
      { slug: "acme", name: "Acme Corp", settingsHref: "/w/acme/settings" },
      { slug: "beta", name: "Beta Team", settingsHref: "/w/beta/settings" },
    ]);
  });

  it("yields nothing for DEFAULT_WORKSPACE_OWNER (no workspaces, no details)", () => {
    const error = { response: { data: { error: { code: "DEFAULT_WORKSPACE_OWNER" } } } };
    expect(getBlockingWorkspaces(error)).toEqual([]);
  });
});
