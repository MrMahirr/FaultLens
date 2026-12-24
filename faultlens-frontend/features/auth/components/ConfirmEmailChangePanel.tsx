"use client";

import { useState } from "react";
import { useQueryClient } from "@tanstack/react-query";
import { useTranslations } from "next-intl";
import { AnimatePresence, motion } from "framer-motion";
import { AlertTriangle, CheckCircle2, Clock, MailCheck } from "lucide-react";
import { Button } from "@/shared/components/ui/Button";
import { getApiErrorCode } from "@/shared/api/errors";
import { useConfirmEmailChangeMutation } from "@/features/auth/api/useAuthMutation";
import { useEmailChangePreviewQuery } from "@/features/auth/api/useEmailChangePreview";
import { profileKeys } from "@/features/auth/api/useProfile";
import { AuthHeading } from "@/features/auth/components/AuthHeading";
import { EmailChangePreview } from "@/features/auth/components/EmailChangePreview";
import {
  AuthStateIcon,
  SignedInOrLoginButton,
  TokenPanelExitLink,
  TokenStateNotice,
  useAuthPanelMotion,
  useHashToken,
} from "@/features/auth/components/TokenPanelPrimitives";

type ConfirmChangeState = "ready" | "confirmed" | "missing" | "expired" | "invalid" | "email_taken";

const TOKEN_STATE_BY_CODE: Record<string, ConfirmChangeState> = {
  TOKEN_EXPIRED: "expired",
  INVALID_TOKEN: "invalid",
  EMAIL_TAKEN: "email_taken",
};

interface ConfirmEmailChangePanelProps {
  /** Optional token override (primarily for tests); normally read from window.location.hash. */
  initialToken?: string | null;
}

/**
 * Button-driven e-mail change confirmation panel (`POST /auth/email/change/confirm`).
 * Scrubs `#token=...` from the URL fragment on mount and acts only on explicit button press so
 * link-scanning proxies cannot consume the single-use token. A read-only preview
 * (`POST /auth/email/change/preview`) shows the account and the masked new address first.
 */
export function ConfirmEmailChangePanel({ initialToken }: ConfirmEmailChangePanelProps) {
  const t = useTranslations("auth.confirmEmailChange");
  const queryClient = useQueryClient();
  const confirmMutation = useConfirmEmailChangeMutation();

  const token = useHashToken(initialToken);
  const preview = useEmailChangePreviewQuery(token);
  const [actionState, setActionState] = useState<ConfirmChangeState | null>(null);
  const [bannerError, setBannerError] = useState<string | null>(null);
  const motionProps = useAuthPanelMotion();

  // A dead link is evident from the preview already; the action's own outcome wins afterwards.
  const previewCode = preview.isError ? getApiErrorCode(preview.error) : undefined;
  const previewState = previewCode ? TOKEN_STATE_BY_CODE[previewCode] : undefined;
  const state: ConfirmChangeState = actionState ?? (!token ? "missing" : (previewState ?? "ready"));

  const handleConfirm = () => {
    if (!token || confirmMutation.isPending) return;
    setBannerError(null);
    confirmMutation.mutate(
      { token },
      {
        onSuccess: () => {
          void queryClient.invalidateQueries({ queryKey: profileKeys.all });
          setActionState("confirmed");
        },
        onError: (error) => {
          const code = getApiErrorCode(error);
          const tokenState = code ? TOKEN_STATE_BY_CODE[code] : undefined;
          if (tokenState) {
            setActionState(tokenState);
            return;
          }
          setBannerError(code === "RATE_LIMITED" ? t("errors.rateLimited") : t("errors.retry"));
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

            <EmailChangePreview preview={preview.data} isLoading={preview.isLoading} />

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

        {state === "email_taken" && (
          <TokenStateNotice
            tone="danger"
            icon={<AlertTriangle size={18} />}
            title={t("emailTaken.title")}
            description={t("emailTaken.description")}
          />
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

        {state !== "confirmed" && (
          <TokenPanelExitLink accountLabel={t("goToAccount")} loginLabel={t("backToLogin")} />
        )}
      </motion.div>
    </AnimatePresence>
  );
}
