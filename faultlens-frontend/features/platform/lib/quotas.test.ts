import { describe, expect, it } from "vitest";
import {
  draftOf,
  quotaChanges,
  quotaDraftDirty,
  quotaDraftValid,
  quotaFieldError,
  type QuotaStored,
} from "./quotas";

const stored: QuotaStored = {
  personal: { dailyLines: 1000, projects: 3, members: 1, sources: 5 },
  company: { dailyLines: 100000, projects: 20, members: 50, sources: 100 },
};

describe("quotaFieldError", () => {
  it.each([
    ["", "required"],
    ["  ", "required"],
    ["1.5", "whole"],
    ["abc", "whole"],
    ["1e3", "whole"],
    ["0", "min"],
    ["-4", "min"],
    ["1", undefined],
    [" 25 ", undefined],
    ["2147483647", undefined],
    ["2147483648", "max"],
  ])("%j -> %s", (text, error) => expect(quotaFieldError("projects", text)).toBe(error));

  it("takes more daily lines than a count can be", () => {
    expect(quotaFieldError("dailyLines", "3000000000")).toBeUndefined();
    expect(quotaFieldError("dailyLines", "99999999999999999999")).toBe("max");
  });
});

describe("quota drafts", () => {
  it("starts clean and valid", () => {
    const draft = draftOf(stored);
    expect(quotaDraftDirty(stored, draft)).toBe(false);
    expect(quotaDraftValid(draft)).toBe(true);
    expect(quotaChanges(stored, draft)).toBeUndefined();
  });

  it("does not take a leading zero for a change", () => {
    const draft = draftOf(stored);
    draft.company.projects = "020";
    expect(quotaDraftDirty(stored, draft)).toBe(false);
    expect(quotaChanges(stored, draft)).toBeUndefined();
  });

  it("sends only the changed values", () => {
    const draft = draftOf(stored);
    draft.company.projects = "30";
    draft.personal.sources = " 7 ";
    expect(quotaDraftDirty(stored, draft)).toBe(true);
    expect(quotaChanges(stored, draft)).toEqual({
      company: { projects: 30 },
      personal: { sources: 7 },
    });
  });

  it("is invalid with a bad value, which is never sent", () => {
    const draft = draftOf(stored);
    draft.personal.members = "0";
    expect(quotaDraftValid(draft)).toBe(false);
    expect(quotaChanges(stored, draft)).toBeUndefined();
  });
});
