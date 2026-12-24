"use client";

import { useTranslations } from "next-intl";
import { AtSign, UserRound } from "lucide-react";
import type { EmailChangePreviewResponse } from "@/features/auth/api/authApi";

interface EmailChangePreviewProps {
  preview: EmailChangePreviewResponse | undefined;
  isLoading: boolean;
}

/**
 * Account + masked target address of a pending e-mail change, shown before the user presses
 * confirm/cancel so a forwarded or phished link is recognisable. Renders nothing when the preview
 * is unavailable (the action itself still works).
 */
export function EmailChangePreview({ preview, isLoading }: EmailChangePreviewProps) {
  const t = useTranslations("auth.emailChangePreview");

  if (isLoading) {
    return (
      <div
        className="skel h-[76px]"
        aria-hidden="true"
        data-testid="email-change-preview-loading"
      />
    );
  }
  if (!preview) return null;

  return (
    <dl className="well p-3 stack gap-2 m-0" aria-label={t("label")}>
      <div className="row gap-2 min-w-0">
        <UserRound size={14} className="t3 shrink-0" aria-hidden="true" />
        <dt className="xs t3">{t("account")}</dt>
        <dd className="small font-medium m-0 truncate">{preview.username}</dd>
      </div>
      <div className="row gap-2 min-w-0">
        <AtSign size={14} className="t3 shrink-0" aria-hidden="true" />
        <dt className="xs t3">{t("newEmail")}</dt>
        <dd className="small font-medium mono m-0 truncate">{preview.newEmailMasked}</dd>
      </div>
    </dl>
  );
}
