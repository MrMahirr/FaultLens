import { describe, expect, it } from "vitest";
import {
  MAX_PASSWORD_BYTES,
  MIN_PASSWORD_LENGTH,
  utf8ByteLength,
} from "@/features/auth/lib/validation";
import { generateTemporaryPassword, TEMPORARY_PASSWORD_LENGTH } from "./temporaryPassword";

describe("generateTemporaryPassword", () => {
  it("meets the password policy and holds every character class", () => {
    for (let i = 0; i < 200; i++) {
      const password = generateTemporaryPassword();
      expect(password).toHaveLength(TEMPORARY_PASSWORD_LENGTH);
      expect(password.length).toBeGreaterThanOrEqual(MIN_PASSWORD_LENGTH);
      expect(utf8ByteLength(password)).toBeLessThanOrEqual(MAX_PASSWORD_BYTES);
      expect(password).toMatch(/[a-z]/);
      expect(password).toMatch(/[A-Z]/);
      expect(password).toMatch(/[0-9]/);
      expect(password).toMatch(/[^A-Za-z0-9]/);
    }
  });

  it("leaves out letters that read alike", () => {
    for (let i = 0; i < 200; i++) expect(generateTemporaryPassword()).not.toMatch(/[Il1Oo0]/);
  });

  it("is different every time", () => {
    const seen = new Set(Array.from({ length: 50 }, () => generateTemporaryPassword()));
    expect(seen.size).toBe(50);
  });

  it("never goes below the policy minimum", () => {
    expect(generateTemporaryPassword(3).length).toBeGreaterThanOrEqual(MIN_PASSWORD_LENGTH);
  });
});
