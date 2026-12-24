"use client";

import { useState } from "react";
import { useTranslations } from "next-intl";
import { CheckCircle2, X } from "lucide-react";
import { useIsClient } from "@/shared/hooks/useIsClient";
import { useOneShotQueryParam } from "@/shared/hooks/useOneShotQueryParam";

/**
 * Displays a dismissible one-time notice banner on the public landing page
 * (e.g. `/?notice=account_deleted` after immediate account deletion) and scrubs `?notice=`.
 */
export function LandingNotice() {
  const t = useTranslations("landing.notices");
  const isClient = useIsClient();
  const notice = useOneShotQueryParam("notice");
  const [dismissed, setDismissed] = useState(false);

  if (!isClient || dismissed || notice !== "account_deleted") return null;

  return (
    <div className="max-w-[1160px] mx-auto px-4 sm:px-6 pt-5">
      <div className="banner c-ok items-center justify-between" role="status" aria-live="polite">
        <div className="row gap-2.5 min-w-0">
          <CheckCircle2 size={15} aria-hidden="true" />
          <p className="small">{t("accountDeleted")}</p>
        </div>
        <button
          type="button"
          className="btn btn-ghost btn-sm btn-icon shrink-0"
          aria-label={t("dismiss")}
          onClick={() => setDismissed(true)}
        >
          <X size={14} aria-hidden="true" />
        </button>
      </div>
    </div>
  );
}
