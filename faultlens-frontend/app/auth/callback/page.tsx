"use client";

import { Suspense } from "react";
import { AuthShell } from "@/shared/components/layout/AuthShell";
import {
  OAuthCallbackLoadingFallback,
  OAuthCallbackPanel,
} from "@/features/auth/components/OAuthCallbackPanel";

/**
 * Public OAuth2 callback landing page (outside `(auth)` so already-signed-in users receiving
 * link-flow errors like `IDENTITY_IN_USE` are not bounced away by AuthLayout).
 */
export default function OAuthCallbackPage() {
  return (
    <AuthShell>
      <Suspense fallback={<OAuthCallbackLoadingFallback />}>
        <OAuthCallbackPanel />
      </Suspense>
    </AuthShell>
  );
}
