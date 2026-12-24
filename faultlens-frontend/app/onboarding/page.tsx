"use client";

import { AuthGuard } from "@/shared/components/layout/AppShell";
import { AuthShell } from "@/shared/components/layout/AuthShell";
import { OnboardingForm } from "@/features/workspaces/components/OnboardingForm";

/**
 * First-run workspace & profile setup after Google sign-up (`/auth/callback?new=1`).
 * Protected by both proxy.ts and AuthGuard so only authenticated sessions can access it.
 */
export default function OnboardingPage() {
  return (
    <AuthGuard>
      <AuthShell>
        <OnboardingForm />
      </AuthShell>
    </AuthGuard>
  );
}
