import { describe, expect, it } from "vitest";
import { isOverLimit, usageLevel, usagePercent } from "./usage";

describe("usageLevel", () => {
  it("is calm below 80 %, warning from 80 %, full at 100 % and above", () => {
    expect(usageLevel({ used: 79, limit: 100 }, false)).toBe("calm");
    expect(usageLevel({ used: 80, limit: 100 }, false)).toBe("warning");
    expect(usageLevel({ used: 99, limit: 100 }, false)).toBe("warning");
    expect(usageLevel({ used: 100, limit: 100 }, false)).toBe("full");
    expect(usageLevel({ used: 130, limit: 100 }, false)).toBe("full");
  });

  it("is unlimited without a limit or for an unlimited workspace, unknown without a count", () => {
    expect(usageLevel({ used: 5, limit: null }, false)).toBe("unlimited");
    expect(usageLevel({ used: 5, limit: 10 }, true)).toBe("unlimited");
    expect(usageLevel({ used: null, limit: 10 }, false)).toBe("unknown");
  });
});

describe("usagePercent / isOverLimit", () => {
  it("rounds down and never exceeds 100", () => {
    expect(usagePercent({ used: 999, limit: 1000 })).toBe(99);
    expect(usagePercent({ used: 250, limit: 100 })).toBe(100);
    expect(usagePercent({ used: null, limit: 100 })).toBe(0);
    expect(isOverLimit({ used: 11, limit: 10 })).toBe(true);
    expect(isOverLimit({ used: 10, limit: 10 })).toBe(false);
  });
});

describe("usagePercent rounding", () => {
  it.each([29, 57, 58])("shows %i of 100 as it is", (used) =>
    expect(usagePercent({ used, limit: 100 })).toBe(used),
  );
});
