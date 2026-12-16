"use client";

import { useEffect, useState, type ReactNode } from "react";
import Link from "next/link";
import { LogIn, Settings } from "lucide-react";
import { useAuthStore } from "@/features/auth/store/auth.store";
import { useMotionAllowed } from "@/shared/hooks/useMotionAllowed";
import { cn } from "@/shared/lib/utils";
import { AuthHeading } from "@/features/auth/components/AuthHeading";

const PANEL_TRANSITION = { duration: 0.2, ease: [0.2, 0, 0, 1] as const };

/** Extracts `#token=...` from the browser URL fragment (never sent to servers or Referer). */
export function readTokenFromHash(): string | null {
  if (typeof window === "undefined") return null;
  const hash = window.location.hash;
  if (!hash || hash.length <= 1) return null;
  const params = new URLSearchParams(hash.slice(1));
  const token = params.get("token")?.trim();
  return token ? token : null;
}

/**
 * Reads `#token=...` from the URL fragment on mount and immediately scrubs the hash from browser
 * history so the single-use secret never lingers in the address bar or history stack.
 */
export function useHashToken(initialToken?: string | null): string | null {
  const [token] = useState<string | null>(() => {
    if (initialToken !== undefined) return initialToken;
    return readTokenFromHash();
  });

  useEffect(() => {
    if (initialToken === undefined && readTokenFromHash()) {
      window.history.replaceState(null, "", window.location.pathname + window.location.search);
    }
  }, [initialToken]);

  return token;
}

/** Shared Instrument icon badge used on public token confirmation screens. */
export function AuthStateIcon({
  children,
  tone = "accent",
}: {
  children: ReactNode;
  tone?: "accent" | "danger";
}) {
  return (
    <span
      className={cn(
        "inline-flex items-center justify-center w-10 h-10 rounded-[var(--r-sm)] border bg-[var(--surface)]",
        tone === "danger"
          ? "border-[color-mix(in_srgb,var(--crit)_40%,transparent)] text-error"
          : "border-[var(--line-2)] text-accent",
      )}
      aria-hidden="true"
    >
      {children}
    </span>
  );
}

interface TokenStateNoticeProps {
  icon: ReactNode;
  title: string;
  description?: string;
  tone?: "accent" | "danger";
  children?: ReactNode;
}

/** One terminal/neutral state of a token screen: icon badge, focusable heading, description. */
export function TokenStateNotice({
  icon,
  title,
  description,
  tone = "accent",
  children,
}: TokenStateNoticeProps) {
  return (
    <div className="stack gap-2">
      <AuthStateIcon tone={tone}>{icon}</AuthStateIcon>
      <AuthHeading>{title}</AuthHeading>
      {description && <p className="small t3">{description}</p>}
      {children}
    </div>
  );
}

/** Secondary exit link under a token screen: account settings when signed in, else login. */
export function TokenPanelExitLink({
  accountLabel,
  loginLabel,
}: {
  accountLabel: string;
  loginLabel: string;
}) {
  const isSignedIn = useAuthStore((state) => state.user !== null);
  return (
    <p className="xs t3 text-center">
      {isSignedIn ? (
        <Link href="/account?tab=account" className="link">
          {accountLabel}
        </Link>
      ) : (
        <Link href="/login" className="link">
          {loginLabel}
        </Link>
      )}
    </p>
  );
}

/** Primary call to action after a token screen succeeds: account settings when signed in, else login. */
export function SignedInOrLoginButton({
  accountLabel,
  loginLabel,
}: {
  accountLabel: string;
  loginLabel: string;
}) {
  const isSignedIn = useAuthStore((state) => state.user !== null);
  return isSignedIn ? (
    <Link href="/account?tab=account" className="btn btn-primary w-full justify-center">
      <Settings size={16} aria-hidden="true" />
      {accountLabel}
    </Link>
  ) : (
    <Link href="/login" className="btn btn-primary w-full justify-center">
      <LogIn size={16} aria-hidden="true" />
      {loginLabel}
    </Link>
  );
}

/** Motion props for state transitions on auth/confirm panels, gated by `useMotionAllowed`. */
export function useAuthPanelMotion() {
  const motionAllowed = useMotionAllowed();
  return motionAllowed
    ? {
        initial: { opacity: 0, y: 6 },
        animate: { opacity: 1, y: 0 },
        exit: { opacity: 0, y: -4 },
        transition: PANEL_TRANSITION,
      }
    : {
        initial: false as const,
        animate: { opacity: 1, y: 0 },
        exit: { opacity: 1, y: 0 },
        transition: { duration: 0 },
      };
}
