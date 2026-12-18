import { beforeEach, describe, expect, it } from "vitest";
import { clearLastUsedProject } from "@/features/workspaces/hooks/lastProject";
import { workspace } from "../testing/fixtures";
import { destinationAfterLeaving } from "./leave";

describe("destinationAfterLeaving", () => {
  beforeEach(() => clearLastUsedProject());

  it("opens a project of another workspace", () => {
    const left = workspace({ id: 10 });
    const other = workspace({
      id: 20,
      slug: "beta",
      projects: [{ id: 201, slug: "mobile", name: "Mobile", role: "VIEWER" }],
    });
    expect(destinationAfterLeaving([left, other], 10)).toBe("/w/beta/p/mobile/dashboard");
  });

  it("opens another workspace's page when it has no project to open", () => {
    expect(
      destinationAfterLeaving(
        [workspace({ id: 10 }), workspace({ id: 20, slug: "beta", projects: [] })],
        10,
      ),
    ).toBe("/w/beta");
  });

  it("falls back to the account page when nothing is left", () => {
    expect(destinationAfterLeaving([workspace({ id: 10 })], 10)).toBe("/account");
  });
});
