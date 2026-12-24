"use client";

import { useState } from "react";
import { useQueryClient } from "@tanstack/react-query";
import { useTranslations } from "next-intl";
import { AnimatePresence, motion } from "framer-motion";
import { AlertTriangle, CheckCircle2, Clock, ShieldAlert } from "lucide-react";
import { Button } from "@/shared/components/ui/Button";
import { getApiErrorCode } from "@/shared/api/errors";
import { useCancelEmailChangeMutation } from "@/features/auth/api/useAuthMutation";
import { useEmailChangePreviewQuery } from "@/features/auth/api/useEmailChangePreview";
import { profileKeys } from "@/features/auth/api/useProfile";
import { AuthHeading } from "@/features/auth/components/AuthHeading";
import { EmailChangePreview } from "@/features/auth/components/EmailChangePreview";
import {
  TokenPanelExitLink,
  TokenStateNotice,
  useAuthPanelMotion,
  useHashToken,
} from "@/features/auth/components/TokenPanelPrimitives";

type CancelState = "ready" | "cancelled" | "missing" | "expired" | "invalid";

const TOKEN_STATE_BY_CODE: Record<string, CancelState> = {
  TOKEN_EXPIRED: "expired",
  INVALID_TOKEN: "invalid",
};

interface CancelEmailChangePanelProps {
  /** Optional token override (primarily for tests); normally read from window.location.hash. */
  initialToken?: string | null;
}

/**
 * One-click "this wasn't me" page linked from the notice sent to the OLD address
 * (`POST /auth/email/change/cancel`). Works without signing in; scrubs `#token=...` on mount and
 * acts only on an explicit button press so link scanners cannot cancel on the user's behalf.
 */
export function CancelEmailChangePanel({ initialToken }: CancelEmailChangePanelProps) {
  const t = useTranslations("auth.cancelEmailChange");
  const queryClient = useQueryClient();
  const cancelMutation = useCancelEmailChangeMutation();

  const token = useHashToken(initialToken);
  const preview = useEmailChangePreviewQuery(token);
  const [actionState, setActionState] = useState<CancelState | null>(null);
  const [bannerError, setBannerError] = useState<string | null>(null);
  const motionProps = useAuthPanelMotion();

  // Preview is purely informational here: a preview failure (including INVALID_TOKEN) must never
  // hide the cancel button. Only the cancel action's own response can move out of "ready".
  const state: CancelState = actionState ?? (!token ? "missing" : "ready");

  const handleCancel = () => {
    if (!token || cancelMutation.isPending) return;
    setBannerError(null);
    cancelMutation.mutate(
      { token },
      {
        onSuccess: () => {
          void queryClient.invalidateQueries({ queryKey: profileKeys.all });
          setActionState("cancelled");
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
            <TokenStateNotice
              tone="danger"
              icon={<ShieldAlert size={18} />}
              title={t("title")}
              description={t("subtitle")}
            />

            <EmailChangePreview preview={preview.data} isLoading={preview.isLoading} />

            {bannerError && (
              <div className="banner c-crit" role="alert">
                <AlertTriangle size={14} aria-hidden="true" />
                <p>{bannerError}</p>
              </div>
            )}

            <Button
              type="button"
              variant="danger"
              solid
              size="lg"
              fullWidth
              loading={cancelMutation.isPending}
              icon={<ShieldAlert size={16} aria-hidden="true" />}
              onClick={handleCancel}
            >
              {cancelMutation.isPending ? t("cancelling") : t("cancelButton")}
            </Button>
          </>
        )}

        {state === "cancelled" && (
          <TokenStateNotice
            icon={<CheckCircle2 size={18} />}
            title={t("cancelled.title")}
            description={t("cancelled.description")}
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

        <TokenPanelExitLink accountLabel={t("goToAccount")} loginLabel={t("backToLogin")} />
      </motion.div>
    </AnimatePresence>
  );
}
