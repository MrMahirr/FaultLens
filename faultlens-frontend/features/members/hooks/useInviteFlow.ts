"use client";

import { useEffect, useRef, useState } from "react";
import { useRouter } from "next/navigation";
import { useQueryClient } from "@tanstack/react-query";
import { getApiErrorCode, getApiErrorDetails } from "@/shared/api/errors";
import { revokeSession } from "@/shared/api/session";
import { navigateTo } from "@/shared/lib/navigation";
import { useMotionAllowed } from "@/shared/hooks/useMotionAllowed";
import { storeSessionFromToken } from "@/features/auth/store/auth.store";
import { clearLocalSessionKeepingInvite } from "@/features/auth/lib/localSession";
import { clearPendingInvite, INVITE_PATH } from "@/features/auth/lib/pendingInvite";
import { workspaceKeys } from "@/features/workspaces/api/useWorkspacesQuery";
import type { Workspace } from "@/features/workspaces/types/workspace.types";
import type { LoginResponse } from "@/features/auth/api/authApi";
import { InvitationLinkApi } from "../api/invitationApi";
import { useAcceptInvitation } from "../api/useInvitationLink";
import { findJoinedWorkspace, joinedWorkspacePath } from "../lib/joined";
import type { InvitationPreview } from "../types/member.types";

/** Delay before a joined member is taken to the workspace (the button skips it). */
export const REDIRECT_DELAY_MS = 1200;

/** What an accept or a registration ended in, when it is not a plain failure to retry. */
export type InviteOutcome =
  | { kind: "joined"; path: string; workspaceName: string }
  | { kind: "mismatch"; masked: string | null }
  | { kind: "unverified" }
  | { kind: "managed" }
  | { kind: "alreadyMember" }
  | { kind: "expired" }
  | { kind: "invalid" };

/**
 * What happens after the person decides: accepting with the signed-in account (or the registration
 * form's result), the screen that ends in, the timed way on to the workspace, and switching to
 * another account. The token is dropped on success and on a final failure; it is kept where another
 * account may still use it (wrong account, unverified e-mail, managed account).
 */
export function useInviteFlow(
  token: string | null,
  preview: InvitationPreview | null,
  /** Asks what the link is for once more (the address got an account while the form was open). */
  retryPreview: () => void,
) {
  const router = useRouter();
  const queryClient = useQueryClient();
  const motionAllowed = useMotionAllowed();
  const accept = useAcceptInvitation(token ?? "");
  // An end state belongs to the link it came from: a new link in the same tab starts clean.
  const [ended, setEnded] = useState<{ token: string | null; outcome: InviteOutcome } | null>(null);
  const outcome = ended?.token === token ? ended.outcome : null;
  const setOutcome = (next: InviteOutcome) => setEnded({ token, outcome: next });
  const [finishing, setFinishing] = useState(false);
  const redirectTimer = useRef<ReturnType<typeof setTimeout> | null>(null);

  const joinedPath = outcome?.kind === "joined" ? outcome.path : null;
  useEffect(() => {
    // Reduced motion / motion off: no timed redirect, the button is the only way on.
    if (joinedPath === null || !motionAllowed) return;
    redirectTimer.current = setTimeout(() => router.replace(joinedPath), REDIRECT_DELAY_MS);
    return () => {
      if (redirectTimer.current) clearTimeout(redirectTimer.current);
    };
  }, [joinedPath, motionAllowed, router]);

  const joined = (workspace: Workspace) =>
    setOutcome({
      kind: "joined",
      path: joinedWorkspacePath(workspace),
      workspaceName: workspace.name,
    });

  /** The link will never work: forget it and end on the screen that says so. */
  const linkDied = (code: "INVALID_TOKEN" | "TOKEN_EXPIRED") => {
    clearPendingInvite();
    setOutcome({ kind: code === "TOKEN_EXPIRED" ? "expired" : "invalid" });
  };

  const doAccept = () => {
    if (!token || accept.isPending) return;
    accept.mutate(undefined, {
      onSuccess: joined,
      onError: (error) => {
        const code = getApiErrorCode(error);
        if (code === "INVITATION_EMAIL_MISMATCH") {
          setOutcome({
            kind: "mismatch",
            masked: getApiErrorDetails(error)[0] ?? preview?.emailMasked ?? null,
          });
        } else if (code === "EMAIL_NOT_VERIFIED") {
          setOutcome({ kind: "unverified" });
        } else if (code === "ACCOUNT_MANAGED") {
          setOutcome({ kind: "managed" });
        } else if (code === "ALREADY_MEMBER") {
          clearPendingInvite();
          setOutcome({ kind: "alreadyMember" });
        } else if (code === "INVALID_TOKEN" || code === "TOKEN_EXPIRED") {
          linkDied(code);
        }
        // Anything else (the network, a limit, a concurrent change) stays on the button, with a banner.
      },
    });
  };

  const switchAccount = () => {
    revokeSession();
    // Signing out forgets the invitation, as it must for everyone else; this one keeps it on purpose,
    // so the next account lands on the same invitation after the full reload.
    clearLocalSessionKeepingInvite(token, queryClient);
    navigateTo(INVITE_PATH);
  };

  /** "Not now": the invitation is dropped and the person goes on to where they would have gone. */
  const dismiss = (signedIn: boolean) => {
    clearPendingInvite();
    router.replace(signedIn ? "/dashboard" : "/login");
  };

  /**
   * The invited address made an account: that is done once `register` has answered. Sign it in
   * (the screen shows "finishing" meanwhile, not a half-signed-in page), then look for the workspace
   * it joined with the new token. If that lookup fails the account is still fine: go to the dashboard.
   */
  const registered = async (session: LoginResponse) => {
    if (!preview) return;
    clearPendingInvite();
    setFinishing(true);
    storeSessionFromToken(session.token, { mustChangePassword: session.mustChangePassword });
    try {
      const workspaces = await InvitationLinkApi.workspacesOf(session.token);
      void queryClient.invalidateQueries({ queryKey: workspaceKeys.all });
      const workspace = findJoinedWorkspace(workspaces, preview);
      if (workspace) {
        joined(workspace);
        setFinishing(false);
        return;
      }
    } catch {
      // Fall through: the account exists and is signed in.
    }
    router.replace("/dashboard");
  };

  /**
   * A registration that failed for a reason that ends the form: the link died (a final screen, the
   * token forgotten), or the address has an account by now (ask the preview again: the sign-in view
   * replaces the form). Returns whether it took the failure over.
   */
  const registerFailed = (error: unknown): boolean => {
    const code = getApiErrorCode(error);
    if (code === "INVALID_TOKEN" || code === "TOKEN_EXPIRED") {
      linkDied(code);
      return true;
    }
    if (code === "EMAIL_TAKEN") {
      retryPreview();
      return true;
    }
    return false;
  };

  const continueToWorkspace = () => {
    if (outcome?.kind !== "joined") return;
    if (redirectTimer.current) clearTimeout(redirectTimer.current);
    router.replace(outcome.path);
  };

  return {
    outcome,
    finishing,
    accepting: accept.isPending,
    acceptError: accept.error,
    automaticRedirect: motionAllowed,
    doAccept,
    switchAccount,
    dismiss,
    registered,
    registerFailed,
    continueToWorkspace,
  };
}
