import { AxiosError, AxiosHeaders } from "axios";
import { describe, expect, it } from "vitest";
import {
  describeMemberError,
  memberErrorField,
  MEMBER_ERROR_CODES,
  scopesToRefreshAfter,
} from "./errors";
import { MESSAGES } from "@/messages";

function apiError(status: number, code: string, extra: Record<string, unknown> = {}, headers = {}) {
  const config = { headers: new AxiosHeaders() };
  return new AxiosError("x", String(status), config, null, {
    status,
    statusText: "",
    config,
    headers,
    data: { success: false, error: { code, message: "English words", ...extra } },
  });
}

describe("describeMemberError", () => {
  it("has a text, in both languages, for every known code", () => {
    for (const code of MEMBER_ERROR_CODES) {
      expect(MESSAGES.tr.members.errors, code).toHaveProperty(code);
      expect(MESSAGES.en.members.errors, code).toHaveProperty(code);
    }
  });

  it("uses the code as the key, never the server's message", () => {
    expect(describeMemberError(apiError(409, "INVITATION_EXISTS"))).toMatchObject({
      key: "INVITATION_EXISTS",
    });
  });

  it("falls back to the generic text for an unknown code", () => {
    expect(describeMemberError(apiError(500, "SOMETHING_NEW")).key).toBe("generic");
  });

  it("says the network is gone when nothing answered", () => {
    expect(describeMemberError(new Error("Network Error")).key).toBe("network");
  });

  it("offers a retry only for CONCURRENT_CHANGE", () => {
    expect(describeMemberError(apiError(409, "CONCURRENT_CHANGE")).retryable).toBe(true);
    expect(describeMemberError(apiError(409, "LAST_OWNER")).retryable).toBe(false);
  });

  it("sends EMAIL_NOT_VERIFIED to the account page", () => {
    expect(describeMemberError(apiError(403, "EMAIL_NOT_VERIFIED")).needsVerifiedEmail).toBe(true);
  });

  it("says how long to wait on RATE_LIMITED when the server says so", () => {
    expect(
      describeMemberError(apiError(429, "RATE_LIMITED", {}, { "retry-after": "30" })),
    ).toMatchObject({
      key: "rateLimitedWait",
      values: { seconds: 30 },
    });
    expect(describeMemberError(apiError(429, "RATE_LIMITED")).key).toBe("RATE_LIMITED");
  });

  it.each([
    [30, "rateLimitedWait", { seconds: 30 }],
    [90, "rateLimitedWait", { seconds: 90 }],
    [1800, "rateLimitedWaitMinutes", { minutes: 30 }],
    [5400, "rateLimitedWaitMinutes", { minutes: 90 }],
    [5401, "rateLimitedWaitHours", { hours: 2 }],
    [79234, "rateLimitedWaitHours", { hours: 23 }],
  ])("shows a wait of %s seconds in the unit a person reads", (seconds, key, values) => {
    expect(
      describeMemberError(apiError(429, "RATE_LIMITED", {}, { "retry-after": String(seconds) })),
    ).toMatchObject({ key, values });
  });

  it("names the masked address of a mismatch, from the error details", () => {
    expect(
      describeMemberError(
        apiError(403, "INVITATION_EMAIL_MISMATCH", { details: ["n***@acme.com"] }),
      ),
    ).toMatchObject({ key: "INVITATION_EMAIL_MISMATCH", values: { email: "n***@acme.com" } });
    expect(describeMemberError(apiError(403, "INVITATION_EMAIL_MISMATCH")).key).toBe(
      "invitationEmailMismatchUnknown",
    );
  });
});

describe("memberErrorField", () => {
  it("points username and e-mail errors at their field", () => {
    expect(memberErrorField(apiError(409, "USERNAME_TAKEN"))).toBe("username");
    expect(memberErrorField(apiError(409, "EMAIL_TAKEN"))).toBe("email");
    expect(memberErrorField(apiError(409, "LAST_OWNER"))).toBeUndefined();
  });
});

describe("scopesToRefreshAfter", () => {
  it("names the lists a refusal proves out of date", () => {
    expect(scopesToRefreshAfter(apiError(404, "MEMBER_NOT_FOUND"))).toEqual(["members"]);
    expect(scopesToRefreshAfter(apiError(403, "ADMIN_PROTECTED"))).toEqual(["members"]);
    expect(scopesToRefreshAfter(apiError(403, "OWNER_PROTECTED"))).toEqual(["members"]);
    expect(scopesToRefreshAfter(apiError(409, "NOT_MANAGED"))).toEqual(["members"]);
    expect(scopesToRefreshAfter(apiError(409, "LAST_OWNER"))).toEqual(["members"]);
    expect(scopesToRefreshAfter(apiError(404, "INVITATION_NOT_FOUND"))).toEqual(["invitations"]);
    expect(scopesToRefreshAfter(apiError(403, "ACCESS_DENIED"))).toEqual(["workspaces"]);
    expect(scopesToRefreshAfter(apiError(404, "WORKSPACE_NOT_FOUND"))).toEqual(["workspaces"]);
  });

  it("reloads the workspaces when a project was deleted under an open form", () => {
    expect(scopesToRefreshAfter(apiError(404, "PROJECT_NOT_FOUND"))).toEqual(["workspaces"]);
  });

  it("reloads the workspaces when the workspace turned out to be a company already", () => {
    expect(scopesToRefreshAfter(apiError(409, "ALREADY_COMPANY"))).toEqual(["workspaces"]);
  });

  it("reloads the list an invitation refusal proves stale", () => {
    // An open invitation exists: the invitations list lacks it. Already a member: the members list does.
    expect(scopesToRefreshAfter(apiError(409, "INVITATION_EXISTS"))).toEqual(["invitations"]);
    expect(scopesToRefreshAfter(apiError(409, "ALREADY_MEMBER"))).toEqual(["members"]);
  });

  it("leaves everything else alone", () => {
    expect(scopesToRefreshAfter(apiError(409, "USERNAME_TAKEN"))).toEqual([]);
    expect(scopesToRefreshAfter(new Error("Network Error"))).toEqual([]);
  });
});
