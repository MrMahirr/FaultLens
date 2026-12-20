"use client";

import { useState } from "react";
import Link from "next/link";
import { useQueryClient } from "@tanstack/react-query";
import { useTranslations } from "next-intl";
import { AnimatePresence, motion } from "framer-motion";
import { AlertTriangle, CheckCircle2, Clock, Home, ShieldAlert, Trash2 } from "lucide-react";
import { Button } from "@/shared/components/ui/Button";
import { getApiErrorCode } from "@/shared/api/errors";
import { useConfirmAccountDeletionMutation } from "@/features/auth/api/useAccount";
import { clearLocalSession } from "@/features/auth/lib/localSession";
import { AuthHeading } from "@/features/auth/components/AuthHeading";
import {
  AuthStateIcon,
  TokenPanelExitLink,
  TokenStateNotice,
  useAuthPanelMotion,
  useHashToken,
} from "@/features/auth/components/TokenPanelPrimitives";
import {
  getBlockingWorkspaces,
  type BlockingWorkspace,
} from "@/features/settings/lib/workspaceDetails";
import { BlockingWorkspaceList } from "@/features/settings/components/BlockingWorkspaceList";

type DeleteConfirmState =
  | "ready"
  | "deleted"
  | "missing"
  | "expired"
  | "invalid"
  | "ownership_required"
  | "default_workspace_owner"
  | "last_admin"
  | "managed";

const TOKEN_STATE_BY_CODE: Record<string, DeleteConfirmState> = {
  TOKEN_EXPIRED: "expired",
  INVALID_TOKEN: "invalid",
  ACCOUNT_MANAGED: "managed",
  DEFAULT_WORKSPACE_OWNER: "default_workspace_owner",
  LAST_PLATFORM_ADMIN: "last_admin",
};

interface ConfirmAccountDeletionPanelProps {
  /** Optional token override (primarily for tests); normally read from window.location.hash. */
  initialToken?: string | null;
}

/**
 * Button-driven account deletion confirmation panel for passwordless accounts
 * (`POST /account/delete/confirm`). Scrubs `#token=...` on mount, acts only on explicit button
 * press, and clears any local session once deletion succeeds.
 */
export function ConfirmAccountDeletionPanel({ initialToken }: ConfirmAccountDeletionPanelProps) {
  const t = useTranslations("auth.confirmAccountDeletion");
  const queryClient = useQueryClient();
  const confirmMutation = useConfirmAccountDeletionMutation();

  const token = useHashToken(initialToken);
  const [state, setState] = useState<DeleteConfirmState>(token ? "ready" : "missing");
  const [bannerError, setBannerError] = useState<string | null>(null);
  const [blockingWorkspaces, setBlockingWorkspaces] = useState<BlockingWorkspace[]>([]);
  const motionProps = useAuthPanelMotion();

  const handleConfirm = () => {
    if (!token || confirmMutation.isPending) return;
    setBannerError(null);
    confirmMutation.mutate(
      { token },
      {
        onSuccess: () => {
          clearLocalSession(queryClient);
          setState("deleted");
        },
        onError: (error) => {
          const code = getApiErrorCode(error);
          if (code === "OWNERSHIP_TRANSFER_REQUIRED") {
            setBlockingWorkspaces(getBlockingWorkspaces(error));
            setState("ownership_required");
            return;
          }
          const tokenState = code ? TOKEN_STATE_BY_CODE[code] : undefined;
          if (tokenState) {
            setState(tokenState);
            return;
          }
          if (code === "RATE_LIMITED") {
            setBannerError(t("errors.rateLimited"));
            return;
          }
          if (code === "SUPER_OWNER_PROTECTED") {
            setBannerError(t("errors.superOwnerProtected"));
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
              <AuthStateIcon tone="danger">
                <Trash2 size={18} />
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
              variant="danger"
              solid
              size="lg"
              fullWidth
              loading={confirmMutation.isPending}
              icon={<Trash2 size={16} aria-hidden="true" />}
              onClick={handleConfirm}
            >
              {confirmMutation.isPending ? t("confirming") : t("confirmButton")}
            </Button>
          </>
        )}

        {state === "deleted" && (
          <>
            <TokenStateNotice
              icon={<CheckCircle2 size={18} />}
              title={t("deleted.title")}
              description={t("deleted.description")}
            />
            <Link href="/" className="btn btn-primary w-full justify-center">
              <Home size={16} aria-hidden="true" />
              {t("deleted.goHome")}
            </Link>
          </>
        )}

        {state === "ownership_required" && (
          <TokenStateNotice
            tone="danger"
            icon={<AlertTriangle size={18} />}
            title={t("ownershipRequired.title")}
            description={t("ownershipRequired.description")}
          >
            {blockingWorkspaces.length > 0 && (
              <BlockingWorkspaceList workspaces={blockingWorkspaces} />
            )}
          </TokenStateNotice>
        )}

        {state === "default_workspace_owner" && (
          <TokenStateNotice
            tone="danger"
            icon={<AlertTriangle size={18} />}
            title={t("defaultWorkspaceOwner.title")}
            description={t("defaultWorkspaceOwner.description")}
          />
        )}

        {state === "last_admin" && (
          <TokenStateNotice
            tone="danger"
            icon={<ShieldAlert size={18} />}
            title={t("lastAdmin.title")}
            description={t("lastAdmin.description")}
          />
        )}

        {state === "managed" && (
          <TokenStateNotice
            tone="danger"
            icon={<AlertTriangle size={18} />}
            title={t("managed.title")}
            description={t("managed.description")}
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

        {state !== "deleted" && (
          <TokenPanelExitLink accountLabel={t("goToAccount")} loginLabel={t("backToLogin")} />
        )}
      </motion.div>
    </AnimatePresence>
  );
}
