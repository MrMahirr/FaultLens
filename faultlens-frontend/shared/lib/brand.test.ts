import { readFileSync } from "node:fs";
import { describe, expect, it } from "vitest";
import { BRAND_MARK_LOWER, BRAND_MARK_UPPER, brandIconSvg } from "./brand";

describe("brand icon", () => {
  it("keeps app/icon.svg in step with the mark (run `pnpm brand:build`)", () => {
    const icon = readFileSync("app/icon.svg", "utf8").replaceAll("\r\n", "\n");
    expect(icon).toContain(`d="${BRAND_MARK_UPPER}"`);
    expect(icon).toContain(`d="${BRAND_MARK_LOWER}"`);
    expect(icon).toBe(brandIconSvg());
  });
});
