"use client";

import type { ReactNode } from "react";
import { AnimatePresence, motion } from "framer-motion";
import { useAuthConfig } from "@/features/auth/api/useAuthConfig";
import { useAuthPanelMotion } from "@/features/auth/components/TokenPanelPrimitives";
import { useSessionRestore } from "@/features/auth/hooks/useSession";
import { useAuthStore } from "@/features/auth/store/auth.store";
import { useDropExpiredSession } from "../hooks/useDropExpiredSession";
import { useInvitationPreview } from "../hooks/useInvitationPreview";
import { useInviteFlow, type InviteOutcome } from "../hooks/useInviteFlow";
import { useInviteToken } from "../hooks/useInviteToken";
import type { InvitationPreview } from "../types/member.types";
import { InvitePreviewView } from "./InvitePreviewView";
import {
  InviteAlreadyMemberView,
  InviteExpiredView,
  InviteInvalidView,
  InviteJoinedView,
  InviteLoadingView,
  InviteManagedView,
  InviteMismatchView,
  InviteRetryView,
  InviteUnverifiedView,
} from "./InviteStateViews";

/**
 * The page behind an invitation link (P11 / 19, 20). It reads the token from `#token=`, removes it
 * from the address bar and keeps it in sessionStorage for the length of one sign-in, then asks what
 * the link is for (no session sent). Signed out: an existing account signs in (password or Google)
 * and comes back here; a new address registers. Signed in: the person reads who invited them and
 * clicks to accept; nothing is accepted without a click. Every end has its own screen
 * (InviteStateViews); this component only decides which one applies.
 */
export function InviteAcceptPanel({ initialToken }: { initialToken?: string | null }) {
  const motionProps = useAuthPanelMotion();
  const { status: session, failure } = useSessionRestore();
  const username = useAuthStore((state) => state.user?.username ?? "");
  const mustChangePassword = useAuthStore((state) => state.user?.mustChangePassword ?? false);
  const { data: authConfig } = useAuthConfig();
  const token = useInviteToken(initialToken);
  useDropExpiredSession(failure, token);
  const { state, retry } = useInvitationPreview(token);
  const preview = state.status === "ready" ? state.preview : null;
  const flow = useInviteFlow(token, preview, retry);
  const { outcome } = flow;

  let viewKey: string;
  let view: ReactNode;

  if (flow.finishing && !outcome) {
    viewKey = "loading";
    view = <InviteLoadingView />;
  } else if (outcome) {
    ({ viewKey, view } = outcomeView(outcome, username, flow, preview));
  } else if (state.status === "expired") {
    viewKey = "expired";
    view = <InviteExpiredView />;
  } else if (state.status === "invalid") {
    viewKey = token ? "invalid" : "missing";
    view = <InviteInvalidView hasToken={token !== null} />;
  } else if (state.status === "error") {
    viewKey = "retry";
    view = <InviteRetryView error={state.error} onRetry={retry} />;
  } else if (preview && session !== "loading") {
    viewKey = "preview";
    view = (
      <InvitePreviewView
        preview={preview}
        token={token ?? ""}
        signedIn={session === "authenticated"}
        username={username}
        mustChangePassword={mustChangePassword}
        googleEnabled={authConfig?.googleEnabled === true}
        accepting={flow.accepting}
        acceptError={flow.acceptError}
        onAccept={flow.doAccept}
        onSwitchAccount={flow.switchAccount}
        onDismiss={() => flow.dismiss(session === "authenticated")}
        onRegistered={flow.registered}
        onRegisterFailed={flow.registerFailed}
      />
    );
  } else {
    viewKey = "loading";
    view = <InviteLoadingView />;
  }

  return (
    <AnimatePresence mode="wait">
      <motion.div key={viewKey} className="stack gap-5" {...motionProps}>
        {view}
      </motion.div>
    </AnimatePresence>
  );
}

function outcomeView(
  outcome: InviteOutcome,
  username: string,
  flow: ReturnType<typeof useInviteFlow>,
  preview: InvitationPreview | null,
): { viewKey: string; view: ReactNode } {
  switch (outcome.kind) {
    case "joined":
      return {
        viewKey: "joined",
        view: (
          <InviteJoinedView
            workspaceName={outcome.workspaceName}
            automatic={flow.automaticRedirect}
            onContinue={flow.continueToWorkspace}
          />
        ),
      };
    case "mismatch":
      return {
        viewKey: "mismatch",
        view: (
          <InviteMismatchView
            masked={outcome.masked}
            username={username}
            onSwitchAccount={flow.switchAccount}
            onDismiss={() => flow.dismiss(true)}
          />
        ),
      };
    case "unverified":
      return { viewKey: "unverified", view: <InviteUnverifiedView /> };
    case "managed":
      return {
        viewKey: "managed",
        view: (
          <InviteManagedView
            onSwitchAccount={flow.switchAccount}
            onDismiss={() => flow.dismiss(true)}
          />
        ),
      };
    case "alreadyMember":
      return {
        viewKey: "alreadyMember",
        view: (
          <InviteAlreadyMemberView
            workspaceName={preview?.workspaceName ?? ""}
            workspaceType={preview?.workspaceType ?? null}
          />
        ),
      };
    case "expired":
      return { viewKey: "expired", view: <InviteExpiredView /> };
    case "invalid":
      return { viewKey: "invalid", view: <InviteInvalidView hasToken /> };
  }
}
