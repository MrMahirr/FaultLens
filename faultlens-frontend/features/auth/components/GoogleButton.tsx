"use client";

import { useEffect, useState, type MouseEvent } from "react";
import { useTranslations } from "next-intl";
import { Endpoints } from "@/shared/api/endpoints";
import { cn } from "@/shared/lib/utils";

interface GoogleButtonProps {
  /** Override label (e.g. "Try again with Google" on the callback screen). */
  label?: string;
  disabled?: boolean;
  className?: string;
}

/**
 * Official multicolour Google "G" mark per Google Identity branding guidelines.
 * The four fills are mandated brand colours and intentionally stay fixed across themes.
 */
export function GoogleMark() {
  return (
    <svg
      width="18"
      height="18"
      viewBox="0 0 18 18"
      fill="none"
      aria-hidden="true"
      focusable="false"
      className="shrink-0"
    >
      <path
        fill="#4285F4"
        d="M17.64 9.205c0-.639-.057-1.252-.164-1.841H9v3.481h4.844a4.14 4.14 0 0 1-1.796 2.716v2.259h2.908c1.702-1.567 2.684-3.875 2.684-6.615z"
      />
      <path
        fill="#34A853"
        d="M9 18c2.43 0 4.467-.806 5.956-2.18l-2.908-2.259c-.806.54-1.837.86-3.048.86-2.344 0-4.328-1.584-5.036-3.711H.957v2.332A8.997 8.997 0 0 0 9 18z"
      />
      <path
        fill="#FBBC05"
        d="M3.964 10.71A5.41 5.41 0 0 1 3.682 9c0-.593.102-1.17.282-1.71V4.958H.957A8.996 8.996 0 0 0 0 9c0 1.452.348 2.827.957 4.042l3.007-2.332z"
      />
      <path
        fill="#EA4335"
        d="M9 3.58c1.321 0 2.508.454 3.44 1.345l2.582-2.58C13.463.891 11.426 0 9 0A8.997 8.997 0 0 0 .957 4.958L3.964 7.29C4.672 5.163 6.656 3.58 9 3.58z"
      />
    </svg>
  );
}

/**
 * Full-page navigation link that starts the Google OIDC + PKCE flow on the backend.
 * Uses a native anchor (never XHR / Next.js Link) and prevents accidental double-clicks.
 */
export function GoogleButton({ label, disabled = false, className }: GoogleButtonProps) {
  const t = useTranslations("auth.google");
  const [pending, setPending] = useState(false);

  // Restore idle state when the user navigates back from Google via bfcache.
  useEffect(() => {
    const onPageShow = (event: PageTransitionEvent) => {
      if (event.persisted) setPending(false);
    };
    window.addEventListener("pageshow", onPageShow);
    return () => window.removeEventListener("pageshow", onPageShow);
  }, []);

  const blocked = disabled || pending;

  const handleClick = (event: MouseEvent<HTMLAnchorElement>) => {
    if (blocked) {
      event.preventDefault();
      return;
    }
    // Let modified clicks (new tab / window) pass through without locking this tab.
    if (event.metaKey || event.ctrlKey || event.shiftKey || event.altKey || event.button !== 0) {
      return;
    }
    setPending(true);
  };

  return (
    <>
      <a
        href={Endpoints.AUTH.OAUTH_GOOGLE}
        onClick={handleClick}
        aria-disabled={blocked || undefined}
        aria-busy={pending || undefined}
        tabIndex={disabled ? -1 : undefined}
        className={cn(
          "btn btn-google w-full h-11 px-5 text-[14px] justify-center gap-2.5",
          className,
        )}
      >
        {pending ? <span className="spinner" aria-hidden="true" /> : <GoogleMark />}
        <span>{pending ? t("redirecting") : (label ?? t("continue"))}</span>
      </a>
      <span className="sr" role="status" aria-live="polite">
        {pending ? t("redirecting") : ""}
      </span>
    </>
  );
}
