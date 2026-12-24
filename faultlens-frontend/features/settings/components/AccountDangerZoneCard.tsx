"use client";

import { useState } from "react";
import { useTranslations } from "next-intl";
import { AlertTriangle, Trash2 } from "lucide-react";
import { Button } from "@/shared/components/ui/Button";
import { DeleteAccountModal } from "./DeleteAccountModal";

interface AccountDangerZoneCardProps {
  username: string;
  hasPassword: boolean;
  isLoading: boolean;
}

/**
 * Visually distinct Danger Zone card for irreversible account deletion.
 * Never one-click: always opens `DeleteAccountModal` requiring username confirmation (and
 * current password for password-bearing accounts).
 */
export function AccountDangerZoneCard({
  username,
  hasPassword,
  isLoading,
}: AccountDangerZoneCardProps) {
  const t = useTranslations("settings.account.dangerZone");
  const [modalOpen, setModalOpen] = useState(false);

  return (
    <section
      className="card border-[color-mix(in_srgb,var(--crit)_38%,transparent)]"
      aria-labelledby="account-danger-title"
    >
      <div className="panel-h border-b-[color-mix(in_srgb,var(--crit)_25%,transparent)]">
        <h3 id="account-danger-title" className="h3 row text-error">
          <AlertTriangle size={15} aria-hidden="true" />
          {t("title")}
        </h3>
        <span className="xs t3">{t("subtitle")}</span>
      </div>

      <div className="p-4 between gap-4">
        <div className="stack gap-1 min-w-0 max-w-xl">
          <p className="small font-medium">{t("deleteTitle")}</p>
          <p className="xs t3">{t("deleteDescription")}</p>
        </div>

        <Button
          type="button"
          variant="danger"
          size="sm"
          disabled={isLoading || !username}
          icon={<Trash2 size={14} aria-hidden="true" />}
          onClick={() => setModalOpen(true)}
        >
          {t("deleteButton")}
        </Button>
      </div>

      <DeleteAccountModal
        isOpen={modalOpen}
        onClose={() => setModalOpen(false)}
        username={username}
        hasPassword={hasPassword}
      />
    </section>
  );
}
