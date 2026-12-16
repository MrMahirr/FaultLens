"use client";

import { useState } from "react";
import { useTranslations } from "next-intl";
import { AnimatePresence, motion } from "framer-motion";
import { AlertTriangle, CheckCircle2, Clock, MailCheck } from "lucide-react";
import { Button } from "@/shared/components/ui/Button";
import { getApiErrorCode } from "@/shared/api/errors";
import { useConfirmEmailMutation } from "@/features/auth/api/useAuthMutation";
import { AuthHeading } from "@/features/auth/components/AuthHeading";
import {
  AuthStateIcon,
  SignedInOrLoginButton,
  TokenPanelExitLink,
  TokenStateNotice,
  useAuthPanelMotion,
  useHashToken,
} from "@/features/auth/components/TokenPanelPrimitives";

type ConfirmState = "ready" | "confirmed" | "missing" | "expired" | "already_verified" | "invalid";

const TOKEN_STATE_BY_CODE: Record<string, ConfirmState> = {
  TOKEN_EXPIRED: "expired",
  ALREADY_VERIFIED: "already_verified",
  INVALID_TOKEN: "invalid",
};

interface ConfirmEmailPanelProps {
  /** Optional token override (primarily for tests); normally read from window.location.hash. */
  initialToken?: string | null;
}

/**
 * Button-driven e-mail confirmation panel for already-activated accounts (P11 / 14).
 *
 * Reads `#token=...` from the URL fragment on mount, strips it from browser history, and waits
 * for an explicit click so link-scanning proxies cannot burn the single-use token. Works whether
 * the caller is signed in or not and NEVER signs anyone in.
 */
export function ConfirmEmailPanel({ initialToken }: ConfirmEmailPanelProps) {
  const t = useTranslations("auth.confirmEmail");
  const confirmMutation = useConfirmEmailMutation();

  const token = useHashToken(initialToken);
  const [state, setState] = useState<ConfirmState>(token ? "ready" : "missing");
  const [bannerError, setBannerError] = useState<string | null>(null);
  const motionProps = useAuthPanelMotion();

  const handleConfirm = () => {
    if (!token || confirmMutation.isPending) return;
    setBannerError(null);
    confirmMutation.mutate(
      { token },
      {
        onSuccess: () => setState("confirmed"),
        onError: (error) => {
          const code = getApiErrorCode(error);
          const tokenState = code ? TOKEN_STATE_BY_CODE[code] : undefined;
          if (tokenState) {
            setState(tokenState);
            return;
          }
          if (code === "RATE_LIMITED") {
            setBannerError(t("errors.rateLimited"));
            return;
          }
          setBannerError(t("errors.retry"));
        },
      },
    );
  };

  return (
    <AnimatePresence mode="wait">
      <motion.div key={state} className="stack gap-5" {...motionProps}>
        {state === "ready" && (
          <>
            <div className="stack gap-2">
              <AuthStateIcon>
                <MailCheck size={18} />
              </AuthStateIcon>
              <AuthHeading>{t("title")}</AuthHeading>
              <p className="small t3">{t("subtitle")}</p>
            </div>

            {bannerError && (
              <div className="banner c-crit" role="alert">
                <AlertTriangle size={14} aria-hidden="true" />
                <p>{bannerError}</p>
              </div>
            )}

            <Button
              type="button"
              variant="primary"
              size="lg"
              fullWidth
              loading={confirmMutation.isPending}
              icon={<MailCheck size={16} aria-hidden="true" />}
              onClick={handleConfirm}
            >
              {confirmMutation.isPending ? t("confirming") : t("confirmButton")}
            </Button>
          </>
        )}

        {state === "confirmed" && (
          <>
            <TokenStateNotice
              icon={<CheckCircle2 size={18} />}
              title={t("confirmed.title")}
              description={t("confirmed.description")}
            />
            <SignedInOrLoginButton
              accountLabel={t("confirmed.goToAccount")}
              loginLabel={t("confirmed.signIn")}
            />
          </>
        )}

        {state === "already_verified" && (
          <>
            <TokenStateNotice
              icon={<CheckCircle2 size={18} />}
              title={t("alreadyVerified.title")}
              description={t("alreadyVerified.description")}
            />
            <SignedInOrLoginButton
              accountLabel={t("alreadyVerified.goToAccount")}
              loginLabel={t("alreadyVerified.signIn")}
            />
          </>
        )}

        {state === "expired" && (
          <TokenStateNotice
            icon={<Clock size={18} />}
            title={t("expired.title")}
            description={t("expired.description")}
          />
        )}

        {state === "invalid" && (
          <TokenStateNotice
            icon={<AlertTriangle size={18} />}
            title={t("invalid.title")}
            description={t("invalid.description")}
          />
        )}

        {state === "missing" && (
          <div className="stack gap-2">
            <AuthHeading>{t("missingToken.title")}</AuthHeading>
            <p className="small t3">{t("missingToken.description")}</p>
          </div>
        )}

        {state !== "confirmed" && state !== "already_verified" && (
          <TokenPanelExitLink accountLabel={t("goToAccount")} loginLabel={t("backToLogin")} />
        )}
      </motion.div>
    </AnimatePresence>
  );
}
