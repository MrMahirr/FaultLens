"use client";

import type { ReactNode } from "react";
import Link from "next/link";
import { useTranslations } from "next-intl";
import {
  AlertTriangle,
  Building2,
  Clock,
  Link2,
  Lock,
  LogIn,
  MailWarning,
  ServerOff,
  Settings,
  ShieldOff,
  XCircle,
} from "lucide-react";
import { AuthHeading } from "@/features/auth/components/AuthHeading";
import { GoogleButton } from "@/features/auth/components/GoogleButton";

export const KNOWN_OAUTH_ERROR_CODES = [
  "LINK_REQUIRED",
  "ACCOUNT_MANAGED",
  "GOOGLE_EMAIL_UNVERIFIED",
  "REGISTRATION_DISABLED",
  "ACCOUNT_DISABLED",
  "OAUTH_FAILED",
  "OAUTH_CANCELLED",
  "OAUTH_UNAVAILABLE",
  "RATE_LIMITED",
  "IDENTITY_IN_USE",
  "IDENTITY_ALREADY_LINKED",
] as const;

export type OAuthErrorCode = (typeof KNOWN_OAUTH_ERROR_CODES)[number];
export type OAuthErrorMessageKey = OAuthErrorCode | "UNKNOWN";

const KNOWN_ERROR_SET: ReadonlySet<string> = new Set(KNOWN_OAUTH_ERROR_CODES);

export function resolveOAuthErrorKey(raw: string | null): OAuthErrorMessageKey {
  if (raw && KNOWN_ERROR_SET.has(raw)) {
    return raw as OAuthErrorCode;
  }
  return "UNKNOWN";
}

export function OAuthStateIcon({
  children,
  tone = "accent",
}: {
  children: ReactNode;
  tone?: "accent" | "muted" | "crit";
}) {
  const toneClass =
    tone === "crit" ? "text-error" : tone === "muted" ? "text-text-muted" : "text-accent";
  return (
    <span
      className={`inline-flex items-center justify-center w-10 h-10 rounded-[var(--r-sm)] border border-[var(--line-2)] bg-[var(--surface)] ${toneClass}`}
      aria-hidden="true"
    >
      {children}
    </span>
  );
}

function iconForError(code: OAuthErrorMessageKey): {
  icon: ReactNode;
  tone: "accent" | "muted" | "crit";
} {
  switch (code) {
    case "LINK_REQUIRED":
    case "IDENTITY_ALREADY_LINKED":
      return { icon: <Link2 size={18} />, tone: "accent" };
    case "ACCOUNT_MANAGED":
      return { icon: <Building2 size={18} />, tone: "muted" };
    case "GOOGLE_EMAIL_UNVERIFIED":
      return { icon: <MailWarning size={18} />, tone: "crit" };
    case "REGISTRATION_DISABLED":
      return { icon: <Lock size={18} />, tone: "muted" };
    case "ACCOUNT_DISABLED":
      return { icon: <ShieldOff size={18} />, tone: "crit" };
    case "OAUTH_CANCELLED":
      return { icon: <XCircle size={18} />, tone: "muted" };
    case "OAUTH_UNAVAILABLE":
      return { icon: <ServerOff size={18} />, tone: "muted" };
    case "RATE_LIMITED":
      return { icon: <Clock size={18} />, tone: "muted" };
    case "IDENTITY_IN_USE":
    case "OAUTH_FAILED":
    case "UNKNOWN":
      return { icon: <AlertTriangle size={18} />, tone: "crit" };
  }
}

interface OAuthErrorViewProps {
  code: OAuthErrorMessageKey;
  /** True when a persisted user exists in the auth store (after hydration). */
  hasPersistedUser: boolean;
}

/**
 * Renders the error state for `/auth/callback`. Moves screen-reader/keyboard focus to the heading
 * on mount (via `AuthHeading`) without adding a redundant `role="alert"` live region.
 */
export function OAuthErrorView({ code, hasPersistedUser }: OAuthErrorViewProps) {
  const t = useTranslations("auth.oauthCallback");
  const { icon, tone } = iconForError(code);

  const isAccountLinkError = code === "IDENTITY_IN_USE" || code === "IDENTITY_ALREADY_LINKED";
  const showPrimaryGoogleRetry =
    code === "OAUTH_CANCELLED" ||
    code === "GOOGLE_EMAIL_UNVERIFIED" ||
    code === "OAUTH_FAILED" ||
    code === "UNKNOWN";
  const showSecondaryGoogleRetry = code === "OAUTH_UNAVAILABLE";
  const usePasswordLoginLabel = code === "LINK_REQUIRED" || code === "OAUTH_UNAVAILABLE";

  return (
    <div className="stack gap-5">
      <div className="stack gap-2">
        <OAuthStateIcon tone={tone}>{icon}</OAuthStateIcon>
        <AuthHeading>{t(`errors.${code}.title`)}</AuthHeading>
        <p className="small t3 leading-relaxed">{t(`errors.${code}.description`)}</p>
      </div>

      <div className="stack gap-3">
        {isAccountLinkError ? (
          hasPersistedUser ? (
            <Link
              href="/account?tab=account"
              className="btn btn-primary h-11 w-full justify-center"
            >
              <Settings size={16} aria-hidden="true" />
              {t("goToAccount")}
            </Link>
          ) : (
            <Link href="/login" className="btn btn-primary h-11 w-full justify-center">
              <LogIn size={16} aria-hidden="true" />
              {t("backToLogin")}
            </Link>
          )
        ) : showPrimaryGoogleRetry ? (
          <>
            <GoogleButton label={t("tryAgainGoogle")} />
            <div className="row justify-center gap-4 xs t3 pt-2 border-t border-[var(--line)]">
              <Link href="/login" className="link">
                {code === "OAUTH_FAILED" ? t("signInWithPassword") : t("backToLogin")}
              </Link>
              {hasPersistedUser && (
                <Link href="/account?tab=account" className="link">
                  {t("goToAccount")}
                </Link>
              )}
            </div>
          </>
        ) : (
          <>
            <Link href="/login" className="btn btn-primary h-11 w-full justify-center">
              <LogIn size={16} aria-hidden="true" />
              {usePasswordLoginLabel ? t("signInWithPassword") : t("backToLogin")}
            </Link>
            {showSecondaryGoogleRetry && <GoogleButton label={t("tryAgainGoogle")} />}
            {hasPersistedUser && (
              <p className="xs t3 text-center pt-1">
                <Link href="/account?tab=account" className="link">
                  {t("goToAccount")}
                </Link>
              </p>
            )}
          </>
        )}
      </div>
    </div>
  );
}
