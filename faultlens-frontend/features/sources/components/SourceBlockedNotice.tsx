"use client";

import { useTranslations } from "next-intl";
import { cn } from "@/shared/lib/utils";

/** Why an existing source does not run: its type is not permitted in this workspace. */
export function SourceBlockedNotice({ className }: { className?: string }) {
  const t = useTranslations("sources.blocked");
  return (
    <p className={cn("small t2 m-0", className)} role="status" data-testid="source-blocked">
      <strong className="font-medium">{t("title")}</strong> {t("body")}
    </p>
  );
}
