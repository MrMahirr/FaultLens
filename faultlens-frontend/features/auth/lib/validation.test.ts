import { describe, expect, it } from "vitest";
import { isReservedUsername } from "./validation";

describe("isReservedUsername", () => {
  it("rejects system names and the deleted- prefix", () => {
    expect(isReservedUsername("admin")).toBe(true);
    expect(isReservedUsername("deleted-42")).toBe(true);
    expect(isReservedUsername("deleted-")).toBe(true);
  });

  it("accepts ordinary names", () => {
    expect(isReservedUsername("nurettin")).toBe(false);
    expect(isReservedUsername("my-deleted-thing")).toBe(false);
  });
});
