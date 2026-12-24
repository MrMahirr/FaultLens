import { describe, expect, it } from "vitest";
import { RESERVED_SLUGS, slugFromName, slugProblem } from "./slug";

describe("slugProblem", () => {
  it.each(["acme", "acme-2", "a1b", "0day", "x".repeat(40)])("accepts %s", (slug) => {
    expect(slugProblem(slug)).toBeNull();
  });

  it.each(["", "ab", "-acme", "Acme", "acme_corp", "acme corp", "x".repeat(41), "çay"])(
    "rejects the malformed slug %j",
    (slug) => {
      expect(slugProblem(slug)).toBe("invalid");
    },
  );

  it("rejects every reserved word of the backend's list", () => {
    expect([...RESERVED_SLUGS].sort()).toEqual(
      ["account", "api", "invite", "login", "platform", "register", "w"].sort(),
    );
    // "w" and "api" are also too short or reserved: the word list is checked on its own.
    for (const slug of ["login", "register", "platform", "account", "invite"]) {
      expect(slugProblem(slug)).toBe("reserved");
    }
  });
});

describe("slugFromName", () => {
  it("lowercases, strips diacritics (Turkish dotless i included) and joins words with hyphens", () => {
    expect(slugFromName("Ödeme Servisi")).toBe("odeme-servisi");
    expect(slugFromName("ISPARTA Işık İş")).toBe("isparta-isik-is");
  });

  it("collapses punctuation and trims hyphens", () => {
    expect(slugFromName("  --Acme, Inc.!  ")).toBe("acme-inc");
  });

  it("cuts to 40 characters without leaving a trailing hyphen", () => {
    const slug = slugFromName(`${"a".repeat(39)} bbb`);
    expect(slug.length).toBeLessThanOrEqual(40);
    expect(slug.endsWith("-")).toBe(false);
  });

  it("may return something too short; the form then reports it", () => {
    expect(slugProblem(slugFromName("A"))).toBe("invalid");
  });
});
