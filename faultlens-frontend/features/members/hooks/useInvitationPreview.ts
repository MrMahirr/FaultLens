"use client";

import { useCallback, useEffect, useState } from "react";
import { getApiErrorCode } from "@/shared/api/errors";
import { InvitationLinkApi } from "../api/invitationApi";
import { clearPendingInvite } from "@/features/auth/lib/pendingInvite";
import type { InvitationPreview } from "../types/member.types";

export type PreviewState =
  | { status: "loading" }
  | { status: "ready"; preview: InvitationPreview }
  /** Unknown, used, revoked or replaced: the link will never work. */
  | { status: "invalid" }
  /** Only its time is over: the inviter can send it again. */
  | { status: "expired" }
  /** The server could not be asked (network, rate limit): the link may be fine. */
  | { status: "error"; error: unknown };

/** An answer, remembered with the question it belongs to (token and attempt). */
interface Answer {
  key: string;
  state: Exclude<PreviewState, { status: "loading" }>;
}

/**
 * What the link is for (POST /invitations/preview, without a session: the token goes in the body
 * and nowhere else, so it is not a query key and nothing caches it). A final answer (invalid,
 * expired) also removes the remembered token: it will not work later either.
 */
export function useInvitationPreview(token: string | null): {
  state: PreviewState;
  retry: () => void;
} {
  const [attempt, setAttempt] = useState(0);
  const [answer, setAnswer] = useState<Answer | null>(null);
  const key = `${attempt}:${token ?? ""}`;

  useEffect(() => {
    if (!token) return;
    let active = true;
    InvitationLinkApi.preview(token)
      .then((preview) => {
        if (active) setAnswer({ key, state: { status: "ready", preview } });
      })
      .catch((error: unknown) => {
        if (!active) return;
        const code = getApiErrorCode(error);
        if (code === "INVALID_TOKEN" || code === "TOKEN_EXPIRED") {
          clearPendingInvite();
          setAnswer({ key, state: { status: code === "TOKEN_EXPIRED" ? "expired" : "invalid" } });
        } else {
          setAnswer({ key, state: { status: "error", error } });
        }
      });
    return () => {
      active = false;
    };
  }, [token, key]);

  const retry = useCallback(() => {
    setAttempt((value) => value + 1);
  }, []);

  const state: PreviewState = !token
    ? { status: "invalid" }
    : answer?.key === key
      ? answer.state
      : { status: "loading" };
  return { state, retry };
}
