"use client";

import { useTranslations } from "next-intl";
import { AlertTriangle, Trash2 } from "lucide-react";
import { Button } from "@/shared/components/ui/Button";

interface UnreadableWebhookWarningProps {
  removing: boolean;
  disabled?: boolean;
  onRemove: () => void;
  removeLabel?: string;
}

/**
 * Shown on a Slack or generic webhook field when the stored encrypted URL can no longer be
 * decrypted (e.g. after an incomplete key rotation). Offers an explicit Remove action that sends
 * `""` to clear the stored ciphertext while leaving an untouched field (`null`) preserved.
 */
export function UnreadableWebhookWarning({
  removing,
  disabled = false,
  onRemove,
  removeLabel,
}: UnreadableWebhookWarningProps) {
  const t = useTranslations("settings.notifications.unreadable");

  return (
    <div className="banner c-warn between gap-3" role="alert">
      <div className="row gap-2 min-w-0 flex-1">
        <AlertTriangle size={14} className="shrink-0" aria-hidden="true" />
        <p className="xs">{t("warning")}</p>
      </div>
      <Button
        type="button"
        variant="danger"
        size="sm"
        loading={removing}
        disabled={removing || disabled}
        icon={<Trash2 size={13} aria-hidden="true" />}
        aria-label={removeLabel}
        onClick={onRemove}
      >
        {t("remove")}
      </Button>
    </div>
  );
}
