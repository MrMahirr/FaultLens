import { describe, expect, it } from "vitest";
import { helpWorkers } from "./workers";

describe("helpWorkers", () => {
  it.each([undefined, ""])("records four variants at once by default (%j)", (value) => {
    expect(helpWorkers(value)).toBe(4);
  });

  it.each([
    ["1", 1],
    ["6", 6],
  ])("takes HELP_WORKERS=%s", (value, workers) => {
    expect(helpWorkers(value)).toBe(workers);
  });

  it.each(["0", "-2", "1.5", "many", " "])("falls back to one worker for %j", (value) => {
    expect(helpWorkers(value)).toBe(1);
  });
});
