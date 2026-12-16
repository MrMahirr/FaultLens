"use client";

import { useQueryClient } from "@tanstack/react-query";
import { useTranslations } from "next-intl";
import toast from "react-hot-toast";
import { LogOut, MonitorSmartphone } from "lucide-react";
import { Button } from "@/shared/components/ui/Button";
import { useConfirm } from "@/shared/components/ui/ConfirmDialog";
import { useRevokeAllSessionsMutation } from "@/features/auth/api/useAccount";
import { clearLocalSession } from "@/features/auth/lib/localSession";
import { getApiErrorMessage } from "@/shared/api/errors";
import { navigateTo } from "@/shared/lib/navigation";

/**
 * Sessions management card: lets the user revoke every refresh token and bump the session epoch
 * across all devices (including this browser), then clears the local session and routes to
 * `/login?notice=sessions_revoked`.
 */
export function AccountSessionsCard() {
  const t = useTranslations("settings.account.sessions");
  const queryClient = useQueryClient();
  const revokeMutation = useRevokeAllSessionsMutation();
  const { confirm, dialog } = useConfirm();

  const handleRevokeAll = () => {
    confirm({
      title: t("confirmTitle"),
      description: t("confirmDescription"),
      confirmLabel: t("confirmButton"),
      destructive: true,
      onConfirm: async () => {
        try {
          await revokeMutation.mutateAsync();
          clearLocalSession(queryClient);
          navigateTo("/login?notice=sessions_revoked");
        } catch (err) {
          toast.error(getApiErrorMessage(err, t("failed")));
          throw err;
        }
      },
    });
  };

  return (
    <section className="card" aria-labelledby="account-sessions-title">
      <div className="panel-h">
        <h3 id="account-sessions-title" className="h3 row">
          <MonitorSmartphone size={15} className="t3" aria-hidden="true" />
          {t("title")}
        </h3>
      </div>

      <div className="p-4 between gap-4">
        <div className="stack gap-1 min-w-0 max-w-xl">
          <p className="small t2">{t("subtitle")}</p>
          <p className="xs t3">{t("description")}</p>
        </div>

        <Button
          type="button"
          variant="danger"
          size="sm"
          icon={<LogOut size={14} aria-hidden="true" />}
          onClick={handleRevokeAll}
        >
          {t("revokeAll")}
        </Button>
      </div>

      {dialog}
    </section>
  );
}
