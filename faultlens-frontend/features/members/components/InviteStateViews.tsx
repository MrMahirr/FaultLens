"use client";

import Link from "next/link";
import { useTranslations } from "next-intl";
import {
  AlertTriangle,
  ArrowRight,
  CheckCircle2,
  Clock,
  LogIn,
  MailCheck,
  RefreshCw,
  ShieldAlert,
  UserCheck,
  UserX,
} from "lucide-react";
import { Button } from "@/shared/components/ui/Button";
import {
  TokenPanelExitLink,
  TokenStateNotice,
} from "@/features/auth/components/TokenPanelPrimitives";
import type { WorkspaceType } from "@/features/workspaces/types/workspace.types";
import { useWorkspaceList } from "@/features/workspaces/hooks/useWorkspaceList";
import { describeMemberError } from "../lib/errors";
import { findUniqueWorkspace } from "../lib/joined";

/**
 * One small view per end state of an invitation link (the panel picks the one that applies). Each
 * says what happened and offers the one way on.
 */

export function InviteLoadingView() {
  const t = useTranslations("members.invitePage");
  return (
    <div className="stack gap-4" role="status" aria-busy="true">
      <span className="sr">{t("loading")}</span>
      <div className="skel h-10 w-10" aria-hidden="true" />
      <div className="skel h-8 w-64 max-w-full" aria-hidden="true" />
      <div className="skel h-4 w-48 max-w-full" aria-hidden="true" />
      <div className="skel h-36" aria-hidden="true" />
      <div className="skel h-11" aria-hidden="true" />
    </div>
  );
}

/** The way out of a dead link: account settings when signed in, the sign-in page when not. */
function BackOut() {
  const t = useTranslations("members.invitePage");
  return <TokenPanelExitLink accountLabel={t("backToAccount")} loginLabel={t("backToLogin")} />;
}

interface JoinedViewProps {
  workspaceName: string;
  /** With motion the person is taken on by itself; without it the button is the only way. */
  automatic: boolean;
  onContinue: () => void;
}

export function InviteJoinedView({ workspaceName, automatic, onContinue }: JoinedViewProps) {
  const t = useTranslations("members.invitePage.done");
  return (
    <>
      <TokenStateNotice
        icon={<CheckCircle2 size={18} />}
        title={t("title", { workspace: workspaceName })}
        description={automatic ? t("description") : t("descriptionManual")}
      />
      <Button
        variant="primary"
        size="lg"
        fullWidth
        icon={<ArrowRight size={16} aria-hidden="true" />}
        iconPosition="right"
        onClick={onContinue}
      >
        {t("continue")}
      </Button>
    </>
  );
}

/** "Not now": the way out of a dead end that is not the person's to fix. */
export function NotNowButton({ onDismiss }: { onDismiss: () => void }) {
  const t = useTranslations("members.invitePage.accept");
  return (
    <p className="text-center">
      <button type="button" className="link xs t3" onClick={onDismiss}>
        {t("dismiss")}
      </button>
    </p>
  );
}

interface MismatchViewProps {
  /** The invited address, masked; null when neither the error nor the preview named it. */
  masked: string | null;
  username: string;
  onSwitchAccount: () => void;
  onDismiss: () => void;
}

export function InviteMismatchView({
  masked,
  username,
  onSwitchAccount,
  onDismiss,
}: MismatchViewProps) {
  const t = useTranslations("members.invitePage.mismatch");
  return (
    <>
      <TokenStateNotice
        icon={<UserX size={18} />}
        tone="danger"
        title={t("title")}
        description={
          masked
            ? t("description", { email: masked, username })
            : t("descriptionUnknown", { username })
        }
      />
      <Button
        variant="primary"
        size="lg"
        fullWidth
        icon={<LogIn size={16} aria-hidden="true" />}
        onClick={onSwitchAccount}
      >
        {t("switch")}
      </Button>
      <NotNowButton onDismiss={onDismiss} />
    </>
  );
}

export function InviteUnverifiedView() {
  const t = useTranslations("members.invitePage.unverified");
  return (
    <>
      <TokenStateNotice
        icon={<MailCheck size={18} />}
        title={t("title")}
        description={t("description")}
      />
      <Link href="/account?tab=account" className="btn btn-primary w-full justify-center">
        {t("action")}
      </Link>
    </>
  );
}

export function InviteManagedView({
  onSwitchAccount,
  onDismiss,
}: {
  onSwitchAccount: () => void;
  onDismiss: () => void;
}) {
  const t = useTranslations("members.invitePage");
  return (
    <>
      <TokenStateNotice
        icon={<ShieldAlert size={18} />}
        tone="danger"
        title={t("managed.title")}
        description={t("managed.description")}
      />
      <Button variant="secondary" size="lg" fullWidth onClick={onSwitchAccount}>
        {t("mismatch.switch")}
      </Button>
      <NotNowButton onDismiss={onDismiss} />
    </>
  );
}

/**
 * Already in: the link goes to the workspace of the invitation, not to wherever the dashboard would
 * open (a person can belong to several). The invitation names it (name and type), the person's own
 * list has it. Names are not unique: with two matches the link does not guess, it goes to the
 * dashboard.
 */
export function InviteAlreadyMemberView({
  workspaceName,
  workspaceType,
}: {
  workspaceName: string;
  workspaceType: WorkspaceType | null;
}) {
  const t = useTranslations("members.invitePage.alreadyMember");
  const { workspaces } = useWorkspaceList();
  const workspace =
    workspaceType === null ? null : findUniqueWorkspace(workspaces, workspaceName, workspaceType);
  return (
    <>
      <TokenStateNotice
        icon={<UserCheck size={18} />}
        title={t("title")}
        description={t("description")}
      />
      <Link
        href={workspace ? `/w/${workspace.slug}` : "/dashboard"}
        className="btn btn-primary w-full justify-center"
      >
        {t("open")}
      </Link>
    </>
  );
}

export function InviteExpiredView() {
  const t = useTranslations("members.invitePage.expired");
  return (
    <>
      <TokenStateNotice
        icon={<Clock size={18} />}
        title={t("title")}
        description={t("description")}
      />
      <BackOut />
    </>
  );
}

/** A link that is unknown, used or revoked, or that never carried a token at all. */
export function InviteInvalidView({ hasToken }: { hasToken: boolean }) {
  const t = useTranslations("members.invitePage");
  return (
    <>
      <TokenStateNotice
        icon={<AlertTriangle size={18} />}
        tone="danger"
        title={hasToken ? t("invalid.title") : t("missing.title")}
        description={hasToken ? t("invalid.description") : t("missing.description")}
      />
      <BackOut />
    </>
  );
}

/**
 * The server could not be asked: the link may be fine, so it can be tried again. A limit says how
 * long to wait; only a missing answer says the server could not be reached.
 */
export function InviteRetryView({ error, onRetry }: { error: unknown; onRetry: () => void }) {
  const t = useTranslations("members.invitePage.retry");
  const tErrors = useTranslations("members.errors");
  const info = describeMemberError(error);
  return (
    <>
      <TokenStateNotice
        icon={<AlertTriangle size={18} />}
        title={t("title")}
        description={info.key === "network" ? t("description") : tErrors(info.key, info.values)}
      />
      <Button
        variant="primary"
        size="lg"
        fullWidth
        icon={<RefreshCw size={16} aria-hidden="true" />}
        onClick={onRetry}
      >
        {t("button")}
      </Button>
    </>
  );
}
