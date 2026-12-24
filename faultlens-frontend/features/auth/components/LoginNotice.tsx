"use client";

import { useTranslations } from "next-intl";
import { Info } from "lucide-react";
import { useIsClient } from "@/shared/hooks/useIsClient";
import { useOneShotQueryParam } from "@/shared/hooks/useOneShotQueryParam";

/**
 * Displays a one-time notice banner on `/login` (e.g. after `?notice=sessions_revoked`) and
 * removes the `notice` query parameter from the address bar so a reload does not repeat it.
 */
export function LoginNotice() {
  const t = useTranslations("auth.login");
  const isClient = useIsClient();
  const notice = useOneShotQueryParam("notice");

  if (!isClient || notice !== "sessions_revoked") return null;

  return (
    <div className="banner c-info" role="status" aria-live="polite">
      <Info size={14} aria-hidden="true" />
      <p className="xs t2">{t("sessionsRevokedNotice")}</p>
    </div>
  );
}
