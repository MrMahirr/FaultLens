"use client";

import Link from "next/link";
import { useTranslations } from "next-intl";
import { AlertTriangle, LogIn, MailCheck, UserCheck } from "lucide-react";
import { Button } from "@/shared/components/ui/Button";
import { AuthDivider } from "@/features/auth/components/AuthDivider";
import { AuthHeading } from "@/features/auth/components/AuthHeading";
import { GoogleButton } from "@/features/auth/components/GoogleButton";
import { AuthStateIcon } from "@/features/auth/components/TokenPanelPrimitives";
import type { LoginResponse } from "@/features/auth/api/authApi";
import type { InvitationPreview } from "../types/member.types";
import { InviteRegisterForm } from "./InviteRegisterForm";
import { InviteSummary } from "./InviteSummary";
import { MemberErrorBanner } from "./MemberErrorBanner";
import { NotNowButton } from "./InviteStateViews";

interface InvitePreviewViewProps {
  preview: InvitationPreview;
  token: string;
  signedIn: boolean;
  username: string;
  mustChangePassword: boolean;
  googleEnabled: boolean;
  accepting: boolean;
  acceptError: unknown;
  onAccept: () => void;
  onSwitchAccount: () => void;
  /** "Not now": drops the invitation (the stored token) and goes on. */
  onDismiss: () => void;
  onRegistered: (session: LoginResponse) => void;
  /** The registration was refused for good (the link died) or the address has an account now. */
  onRegisterFailed: (error: unknown) => boolean;
}

/** The part for a signed-in account: it accepts with one click, or first has to set its password. */
function SignedInActions({
  username,
  mustChangePassword,
  accepting,
  acceptError,
  onAccept,
  onSwitchAccount,
}: Pick<
  InvitePreviewViewProps,
  "username" | "mustChangePassword" | "accepting" | "acceptError" | "onAccept" | "onSwitchAccount"
>) {
  const t = useTranslations("members.invitePage.accept");

  if (mustChangePassword) {
    return (
      <div className="stack gap-3">
        <p className="banner c-warn small">
          <AlertTriangle size={14} aria-hidden="true" />
          <span>{t("mustChangePassword")}</span>
        </p>
        <Link href="/change-password" className="btn btn-primary w-full justify-center">
          {t("changePassword")}
        </Link>
        <p className="xs t3 text-center">
          {t("signedInAs", { username })} ·{" "}
          <button type="button" className="link" onClick={onSwitchAccount}>
            {t("switchAccount")}
          </button>
        </p>
      </div>
    );
  }
  return (
    <div className="stack gap-3">
      <p className="small t3">{t("description")}</p>
      <MemberErrorBanner error={acceptError} onRetry={onAccept} invitee />
      <Button
        variant="primary"
        size="lg"
        fullWidth
        loading={accepting}
        icon={<UserCheck size={16} aria-hidden="true" />}
        onClick={onAccept}
      >
        {accepting ? t("accepting") : t("button")}
      </Button>
      <p className="xs t3 text-center">
        {t("signedInAs", { username })} ·{" "}
        <button type="button" className="link" onClick={onSwitchAccount}>
          {t("switchAccount")}
        </button>
      </p>
    </div>
  );
}

/** Signed out, with an account: sign in (password or Google) and come back to this page. */
function SignInActions({
  emailMasked,
  googleEnabled,
}: {
  emailMasked: string;
  googleEnabled: boolean;
}) {
  const t = useTranslations("members.invitePage.signIn");
  return (
    <div className="stack gap-3">
      <div className="stack gap-1">
        <h2 className="h3">{t("title")}</h2>
        <p className="small t3">{t("description", { email: emailMasked })}</p>
      </div>
      <Link href="/login" className="btn btn-primary btn-lg w-full justify-center h-11">
        <LogIn size={16} aria-hidden="true" />
        {t("button")}
      </Link>
      {googleEnabled && (
        <>
          <AuthDivider />
          <GoogleButton />
        </>
      )}
    </div>
  );
}

/** The invitation itself, with what the person can do with it in their situation. */
export function InvitePreviewView({
  preview,
  token,
  signedIn,
  googleEnabled,
  onRegistered,
  onRegisterFailed,
  onDismiss,
  ...signedInProps
}: InvitePreviewViewProps) {
  const t = useTranslations("members.invitePage");
  const tRoles = useTranslations("workspaces.roles");

  return (
    <>
      <div className="stack gap-2">
        <AuthStateIcon>
          <MailCheck size={18} />
        </AuthStateIcon>
        <p className="eyebrow">{t("eyebrow")}</p>
        <AuthHeading>{t("title", { workspace: preview.workspaceName })}</AuthHeading>
        <p className="small t3">
          {t("subtitle", { inviter: preview.inviterUsername, role: tRoles(preview.role) })}
        </p>
      </div>

      <InviteSummary preview={preview} />

      {signedIn ? (
        <SignedInActions {...signedInProps} />
      ) : preview.accountExists ? (
        <SignInActions emailMasked={preview.emailMasked} googleEnabled={googleEnabled} />
      ) : (
        <InviteRegisterForm
          token={token}
          emailMasked={preview.emailMasked}
          onRegistered={onRegistered}
          onFailed={onRegisterFailed}
        />
      )}

      <NotNowButton onDismiss={onDismiss} />
    </>
  );
}
