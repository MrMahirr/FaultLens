import {
  getApiErrorCode,
  getApiErrorDetails,
  getApiErrorStatus,
  getApiRetryAfterSeconds,
} from "@/shared/api/errors";

/** Codes of the member, staff and invitation endpoints that have a text of their own. */
export const MEMBER_ERROR_CODES = [
  "INVITATION_EXISTS",
  "ALREADY_MEMBER",
  "INVITATION_NOT_FOUND",
  "INVITATION_EMAIL_MISMATCH",
  "EMAIL_NOT_VERIFIED",
  "ACCOUNT_MANAGED",
  "EMAIL_TAKEN",
  "USERNAME_TAKEN",
  "INVALID_TOKEN",
  "TOKEN_EXPIRED",
  "MAIL_NOT_CONFIGURED",
  "RATE_LIMITED",
  "CONCURRENT_CHANGE",
  "COMPANY_WORKSPACE_REQUIRED",
  "ALREADY_COMPANY",
  "PASSWORD_TOO_SHORT",
  "PASSWORD_TOO_LONG",
  "INVALID_USERNAME",
  "RESERVED_USERNAME",
  "INVALID_EMAIL",
  "OWNER_PROTECTED",
  "ADMIN_PROTECTED",
  "LAST_OWNER",
  "NOT_MANAGED",
  "MEMBER_NOT_FOUND",
  "DUPLICATE_PROJECT",
  "CANNOT_TRANSFER_TO_SELF",
  "EMPTY_UPDATE",
  "ACCESS_DENIED",
  "WORKSPACE_NOT_FOUND",
  "PROJECT_NOT_FOUND",
  "VALIDATION_FAILED",
  "PASSWORD_CHANGE_REQUIRED",
  "QUOTA_EXCEEDED",
  "SUPER_OWNER_PROTECTED",
] as const;

export type MemberErrorCode = (typeof MEMBER_ERROR_CODES)[number];

export function memberErrorCode(error: unknown): MemberErrorCode | undefined {
  const code = getApiErrorCode(error);
  return MEMBER_ERROR_CODES.find((known) => known === code);
}

/** The form field a code belongs to, when it names one; the rest are said once for the form. */
export type MemberErrorField = "username" | "email";

const FIELD_OF: Partial<Record<MemberErrorCode, MemberErrorField>> = {
  USERNAME_TAKEN: "username",
  INVALID_USERNAME: "username",
  RESERVED_USERNAME: "username",
  EMAIL_TAKEN: "email",
  INVALID_EMAIL: "email",
  // Both are about the address typed in the invite form.
  ALREADY_MEMBER: "email",
  INVITATION_EXISTS: "email",
};

export function memberErrorField(error: unknown): MemberErrorField | undefined {
  const code = memberErrorCode(error);
  return code ? FIELD_OF[code] : undefined;
}

/** What the screen needs to say and offer for a failed call. */
export interface MemberErrorInfo {
  /** The message key under `members.errors`; unknown codes use `generic`, no answer `network`. */
  key:
    | MemberErrorCode
    | "QUOTA_EXCEEDED_INVITEE"
    | "generic"
    | "network"
    | "rateLimitedWait"
    | "rateLimitedWaitMinutes"
    | "rateLimitedWaitHours"
    | "invitationEmailMismatchUnknown";
  /** ICU values of the message (`seconds`, `minutes`, `hours`, `email`). */
  values: Record<string, string | number>;
  code?: MemberErrorCode;
  /** The same call may work a moment later (CONCURRENT_CHANGE): offer a retry button. */
  retryable: boolean;
  /** The person has to verify the address on the account page first. */
  needsVerifiedEmail: boolean;
}

const SECONDS_SHOWN_UP_TO = 90;
const MINUTES_SHOWN_UP_TO = 90 * 60;

/** A wait in the unit a person reads: the mail limits last a day, "79234 seconds" is no answer. */
function waitOf(seconds: number): Pick<MemberErrorInfo, "key" | "values"> {
  if (seconds <= SECONDS_SHOWN_UP_TO) return { key: "rateLimitedWait", values: { seconds } };
  if (seconds <= MINUTES_SHOWN_UP_TO) {
    return { key: "rateLimitedWaitMinutes", values: { minutes: Math.ceil(seconds / 60) } };
  }
  return { key: "rateLimitedWaitHours", values: { hours: Math.ceil(seconds / 3600) } };
}

/**
 * Turns an API error into the key of one of our own texts: never the server's English message,
 * and an unknown code gets the generic text. `invitee`: the caller is the invited person (accepting
 * or registering), not a manager.
 */
export function describeMemberError(
  error: unknown,
  options?: { invitee?: boolean },
): MemberErrorInfo {
  const code = memberErrorCode(error);
  const base = { code, retryable: false, needsVerifiedEmail: false, values: {} };

  if (!code) {
    return { ...base, key: getApiErrorStatus(error) === undefined ? "network" : "generic" };
  }
  if (code === "RATE_LIMITED") {
    const seconds = getApiRetryAfterSeconds(error);
    return seconds === undefined
      ? { ...base, key: "RATE_LIMITED" }
      : { ...base, ...waitOf(seconds) };
  }
  if (code === "INVITATION_EMAIL_MISMATCH") {
    const [masked] = getApiErrorDetails(error);
    return masked
      ? { ...base, key: code, values: { email: masked } }
      : { ...base, key: "invitationEmailMismatchUnknown" };
  }
  // The invited person cannot lift the limit: they are told whom to ask, not what to remove.
  if (code === "QUOTA_EXCEEDED" && options?.invitee) {
    return { ...base, key: "QUOTA_EXCEEDED_INVITEE" };
  }
  return {
    ...base,
    key: code,
    retryable: code === "CONCURRENT_CHANGE",
    needsVerifiedEmail: code === "EMAIL_NOT_VERIFIED",
  };
}

/** What a screen reads from the API, to be reloaded after a refusal that proves it out of date. */
export type RefreshScope = "members" | "invitations" | "workspaces";

const REFRESH_AFTER: Partial<Record<MemberErrorCode, RefreshScope[]>> = {
  MEMBER_NOT_FOUND: ["members"],
  OWNER_PROTECTED: ["members"],
  ADMIN_PROTECTED: ["members"],
  NOT_MANAGED: ["members"],
  LAST_OWNER: ["members"],
  INVITATION_NOT_FOUND: ["invitations"],
  // The address already has an open invitation / is already in: the list the person looked at lacks it.
  INVITATION_EXISTS: ["invitations"],
  ALREADY_MEMBER: ["members"],
  // The workspace is a company already (converted elsewhere); a project was deleted: the list that
  // carries the type and the projects is what the form was built from.
  ALREADY_COMPANY: ["workspaces"],
  PROJECT_NOT_FOUND: ["workspaces"],
  ACCESS_DENIED: ["workspaces"],
  WORKSPACE_NOT_FOUND: ["workspaces"],
};

/**
 * The lists a refusal shows to be stale: somebody else removed the member, promoted them, demoted
 * the caller. The screen then reloads them, so the row and its actions match what the server holds.
 */
export function scopesToRefreshAfter(error: unknown): RefreshScope[] {
  const code = memberErrorCode(error);
  return code ? (REFRESH_AFTER[code] ?? []) : [];
}
