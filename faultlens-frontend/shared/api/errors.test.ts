import { describe, expect, it } from "vitest";
import {
  getApiErrorCode,
  getApiErrorDetailEntries,
  getApiErrorMessage,
  getApiErrorStatus,
  getApiRetryAfterSeconds,
} from "./errors";

const axiosError = (data: unknown) => ({ response: { status: 400, data } });

describe("getApiErrorMessage", () => {
  it("reads the ErrorEnvelope shape", () => {
    const error = axiosError({ success: false, error: { code: "X", message: "Geçersiz istek" } });
    expect(getApiErrorMessage(error, "fallback")).toBe("Geçersiz istek");
  });

  it("reads the ApiResponse.message shape", () => {
    expect(
      getApiErrorMessage(axiosError({ success: false, message: "Kaynak bulunamadı" }), "fallback"),
    ).toBe("Kaynak bulunamadı");
  });

  it("falls back for network errors, blank or non-string messages", () => {
    expect(getApiErrorMessage(new Error("Network Error"), "fallback")).toBe("fallback");
    expect(getApiErrorMessage(axiosError({ error: { message: "   " } }), "fallback")).toBe(
      "fallback",
    );
    expect(getApiErrorMessage(axiosError({ message: 42 }), "fallback")).toBe("fallback");
    expect(getApiErrorMessage(undefined, "fallback")).toBe("fallback");
  });
});

describe("getApiErrorCode", () => {
  it("returns the code when present", () => {
    expect(getApiErrorCode(axiosError({ error: { code: "PASSWORD_CHANGE_REQUIRED" } }))).toBe(
      "PASSWORD_CHANGE_REQUIRED",
    );
    expect(getApiErrorCode(axiosError({ message: "x" }))).toBeUndefined();
    expect(getApiErrorCode(null)).toBeUndefined();
  });
});

describe("getApiErrorDetailEntries / getApiErrorStatus", () => {
  it("returns strings and objects alike, and [] when absent", () => {
    const details = ["Acme (acme)", { slug: "beta", name: "Beta" }];
    expect(getApiErrorDetailEntries(axiosError({ error: { details } }))).toEqual(details);
    expect(getApiErrorDetailEntries(axiosError({ error: {} }))).toEqual([]);
    expect(getApiErrorDetailEntries(new Error("x"))).toEqual([]);
  });

  it("reads the HTTP status", () => {
    expect(getApiErrorStatus(axiosError({}))).toBe(400);
    expect(getApiErrorStatus(new Error("x"))).toBeUndefined();
  });
});

describe("getApiRetryAfterSeconds", () => {
  const withHeaders = (headers: unknown) => ({ response: { status: 429, headers } });

  it("reads plain header objects and AxiosHeaders-like getters", () => {
    expect(getApiRetryAfterSeconds(withHeaders({ "retry-after": "90" }))).toBe(90);
    expect(getApiRetryAfterSeconds(withHeaders({ "Retry-After": 30 }))).toBe(30);
    expect(getApiRetryAfterSeconds(withHeaders({ get: () => "45" }))).toBe(45);
  });

  it("ignores missing, zero and malformed values", () => {
    expect(getApiRetryAfterSeconds(withHeaders({}))).toBeUndefined();
    expect(getApiRetryAfterSeconds(withHeaders({ "retry-after": "0" }))).toBeUndefined();
    expect(getApiRetryAfterSeconds(withHeaders({ "retry-after": "soon" }))).toBeUndefined();
    expect(getApiRetryAfterSeconds(new Error("x"))).toBeUndefined();
  });
});
