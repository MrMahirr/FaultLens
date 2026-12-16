"use client";

import { useTranslations } from "next-intl";
import { AnimatePresence, motion } from "framer-motion";
import { useMotionAllowed } from "@/shared/hooks/useMotionAllowed";
import { useAuthStore } from "@/features/auth/store/auth.store";
import { useAuthHydrated } from "@/features/auth/hooks/useAuthHydrated";
import { useOAuthSessionBootstrap } from "@/features/auth/hooks/useOAuthSessionBootstrap";
import {
  KNOWN_OAUTH_ERROR_CODES,
  OAuthErrorView,
  OAuthStateIcon,
  type OAuthErrorCode,
} from "@/features/auth/components/OAuthErrorView";

export { KNOWN_OAUTH_ERROR_CODES, type OAuthErrorCode };

const TRANSITION = { duration: 0.2, ease: [0.2, 0, 0, 1] as const };

export function OAuthCallbackLoadingFallback() {
  const t = useTranslations("auth.oauthCallback");
  return (
    <div className="stack gap-4" role="status" aria-live="polite">
      <OAuthStateIcon tone="muted">
        <span className="spinner w-4 h-4 text-text-muted" aria-hidden="true" />
      </OAuthStateIcon>
      <div className="stack gap-1.5">
        <h1 className="h1">{t("loadingTitle")}</h1>
        <p className="small t3">{t("loadingDescription")}</p>
      </div>
    </div>
  );
}

/**
 * Handles the redirect back from `/api/v1/auth/oauth2/callback/google` (P11 / 16).
 */
export function OAuthCallbackPanel() {
  const motionAllowed = useMotionAllowed();
  const hydrated = useAuthHydrated();
  const persistedUser = useAuthStore((state) => state.user);
  const { errorCode } = useOAuthSessionBootstrap();

  const hasPersistedUser = hydrated && persistedUser !== null;

  const motionProps = motionAllowed
    ? {
        initial: { opacity: 0, y: 6 },
        animate: { opacity: 1, y: 0 },
        exit: { opacity: 0, y: -4 },
        transition: TRANSITION,
      }
    : {
        initial: false as const,
        animate: { opacity: 1, y: 0 },
        exit: { opacity: 1, y: 0 },
        transition: { duration: 0 },
      };

  const viewKey = errorCode ?? "loading";

  return (
    <AnimatePresence mode="wait">
      <motion.div key={viewKey} className="stack gap-5" {...motionProps}>
        {!errorCode ? (
          <OAuthCallbackLoadingFallback />
        ) : (
          <OAuthErrorView code={errorCode} hasPersistedUser={hasPersistedUser} />
        )}
      </motion.div>
    </AnimatePresence>
  );
}
