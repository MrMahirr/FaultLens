import { describe, expect, it } from "vitest";
import { sourceErrorCode, sourceErrorMessage } from "./sourceErrors";

const MESSAGES = {
  SOURCE_TYPE_NOT_ALLOWED: "type text",
  SSH_TARGET_NOT_ALLOWED: "ssh text",
  SOURCE_CHANGED: "changed text",
  QUOTA_EXCEEDED: "quota text",
};
const api = (code: string, message = "server text") => ({
  response: { data: { error: { code, message } } },
});

describe("sourceErrorCode", () => {
  it("reads a known code from the API body or from a kept Error code", () => {
    expect(sourceErrorCode(api("SOURCE_TYPE_NOT_ALLOWED"))).toBe("SOURCE_TYPE_NOT_ALLOWED");
    expect(sourceErrorCode(Object.assign(new Error("x"), { code: "SSH_TARGET_NOT_ALLOWED" }))).toBe(
      "SSH_TARGET_NOT_ALLOWED",
    );
  });

  it("ignores unknown codes", () => {
    expect(sourceErrorCode(api("SOMETHING_ELSE"))).toBeUndefined();
    expect(sourceErrorCode(new Error("x"))).toBeUndefined();
  });
});

describe("sourceErrorMessage", () => {
  it("uses ours for a known code, else the server's, else the fallback", () => {
    expect(sourceErrorMessage(api("SSH_TARGET_NOT_ALLOWED"), MESSAGES, "fallback")).toBe(
      "ssh text",
    );
    expect(sourceErrorMessage(api("SOURCE_CHANGED"), MESSAGES, "fallback")).toBe("changed text");
    expect(sourceErrorMessage(api("QUOTA_EXCEEDED"), MESSAGES, "fallback")).toBe("quota text");
    expect(sourceErrorMessage(api("OTHER"), MESSAGES, "fallback")).toBe("server text");
    expect(sourceErrorMessage(new Error("x"), MESSAGES, "fallback")).toBe("fallback");
  });
});
