"use client";

import { useEffect } from "react";
import { usePathname, useRouter } from "next/navigation";
import { useAuthStore } from "@/features/auth/store/auth.store";
import { useAuthHydrated } from "@/features/auth/hooks/useAuthHydrated";
import { AuthShell } from "@/shared/components/layout/AuthShell";
import { afterSignInPath } from "@/features/auth/lib/pendingInvite";

/** Token confirmation routes that remain accessible even when an access token is in memory. */
const ALLOW_WHEN_SIGNED_IN = new Set([
  "/confirm-email",
  "/confirm-email-change",
  "/cancel-email-change",
  "/confirm-account-deletion",
  "/reset-password",
  // The invitation is accepted by a signed-in account (or by the one it just registered).
  "/invite",
]);

export default function AuthLayout({ children }: { children: React.ReactNode }) {
  const token = useAuthStore((state) => state.token);
  const mustChangePassword = useAuthStore((state) => state.user?.mustChangePassword ?? false);
  const pathname = usePathname();
  const router = useRouter();
  const hydrated = useAuthHydrated();
  const bypassRedirect = pathname !== null && ALLOW_WHEN_SIGNED_IN.has(pathname);

  useEffect(() => {
    if (token && !bypassRedirect) {
      router.replace(mustChangePassword ? "/change-password" : afterSignInPath("/dashboard"));
    }
  }, [token, mustChangePassword, bypassRedirect, router]);

  if (!hydrated) return null;

  // If already authenticated on sign-in/sign-up routes, show empty loader during transition
  if (token && !bypassRedirect) {
    return (
      <div className="min-h-screen bg-bg-primary flex items-center justify-center" role="status">
        <span className="spinner w-6 h-6 text-text-muted" aria-hidden="true" />
      </div>
    );
  }

  return <AuthShell>{children}</AuthShell>;
}
