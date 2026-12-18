"use client";

import { useEffect, useRef, useState } from "react";
import { useRouter, useSearchParams } from "next/navigation";
import { refreshSession } from "@/shared/api/session";
import { useAuthStore } from "@/features/auth/store/auth.store";
import { afterSignInPath } from "@/features/auth/lib/pendingInvite";
import {
  resolveOAuthErrorKey,
  type OAuthErrorMessageKey,
} from "@/features/auth/components/OAuthErrorView";

function scrubCallbackParams(): void {
  if (typeof window === "undefined") return;
  const url = new URL(window.location.href);
  if (!url.searchParams.has("error") && !url.searchParams.has("new")) return;
  url.searchParams.delete("error");
  url.searchParams.delete("new");
  window.history.replaceState(null, "", `${url.pathname}${url.search}${url.hash}`);
}

/**
 * Reads `error` and `new` once from the callback URL, scrubs them from browser history before
 * issuing any network call, and — when no error is present — adopts the HttpOnly refresh cookie
 * via `refreshSession({ adopt: true })` and navigates to `/change-password`, `/onboarding`, or
 * `/dashboard`. Safe under React StrictMode double-invocation.
 */
export function useOAuthSessionBootstrap(): { errorCode: OAuthErrorMessageKey | null } {
  const router = useRouter();
  const searchParams = useSearchParams();

  // Capture query params once so scrubbing the address bar never wipes state or retriggers effects.
  const [params] = useState(() => {
    const rawError = searchParams.get("error");
    return {
      error: rawError !== null ? rawError.trim() || "UNKNOWN" : null,
      isNew: searchParams.get("new") === "1",
    };
  });

  const [bootstrapFailed, setBootstrapFailed] = useState(false);
  const bootstrapPromiseRef = useRef<Promise<string | null> | null>(null);

  useEffect(() => {
    scrubCallbackParams();

    if (params.error) return;

    let active = true;
    bootstrapPromiseRef.current ??= refreshSession({ adopt: true });
    void bootstrapPromiseRef.current.then((token) => {
      if (!active) return;
      if (!token) {
        setBootstrapFailed(true);
        return;
      }
      const mustChangePassword = useAuthStore.getState().user?.mustChangePassword ?? false;
      if (mustChangePassword) {
        router.replace("/change-password");
      } else {
        // A waiting invitation comes first, also for a brand-new account: onboarding can be skipped,
        // the invitation link cannot be opened again from here.
        router.replace(afterSignInPath(params.isNew ? "/onboarding" : "/dashboard"));
      }
    });

    return () => {
      active = false;
    };
  }, [params.error, params.isNew, router]);

  const errorCode: OAuthErrorMessageKey | null = params.error
    ? resolveOAuthErrorKey(params.error)
    : bootstrapFailed
      ? "OAUTH_FAILED"
      : null;

  return { errorCode };
}
