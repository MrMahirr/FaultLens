"use client";

import { useTranslations } from "next-intl";
import { cn } from "@/shared/lib/utils";

/** Why a source is not collecting: the workspace used up its daily log lines; it resumes by itself. */
export function SourceQuotaNotice({ className }: { className?: string }) {
  const t = useTranslations("sources.quotaPaused");
  return (
    <p className={cn("small t2 m-0", className)} role="status" data-testid="source-quota-paused">
      <strong className="font-medium">{t("title")}</strong> {t("body")}
    </p>
  );
}
