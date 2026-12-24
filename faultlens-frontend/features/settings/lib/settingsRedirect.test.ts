import { describe, expect, it } from "vitest";
import { settingsDestination } from "./settingsRedirect";

describe("settingsDestination", () => {
  it.each([
    ["appearance", "/account?tab=appearance"],
    ["account", "/account?tab=account"],
    ["notifications", "/account?tab=notifications"],
  ])("sends the personal tab %s to the account page", (tab, destination) => {
    expect(settingsDestination(tab, false)).toBe(destination);
    expect(settingsDestination(tab, true)).toBe(destination);
  });

  it("sends the installation tabs to /platform for a platform administrator", () => {
    expect(settingsDestination("system", true)).toBe("/platform?tab=system");
    expect(settingsDestination("users", true)).toBe("/platform?tab=users");
  });

  it("keeps everybody else out of a page that would refuse them", () => {
    expect(settingsDestination("system", false)).toBe("/account");
    expect(settingsDestination("users", false)).toBe("/account");
  });

  it("opens the account page without or with an unknown tab", () => {
    expect(settingsDestination(null, true)).toBe("/account");
    expect(settingsDestination("nope", true)).toBe("/account");
  });
});
