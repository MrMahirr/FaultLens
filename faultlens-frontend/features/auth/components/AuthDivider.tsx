"use client";

import { useTranslations } from "next-intl";
import { cn } from "@/shared/lib/utils";

interface AuthDividerProps {
  label?: string;
  className?: string;
}

/** Hairline horizontal separator between password and third-party auth controls. */
export function AuthDivider({ label, className }: AuthDividerProps) {
  const t = useTranslations("auth.divider");

  return (
    <div className={cn("flex items-center gap-3", className)} aria-hidden="true">
      <span className="h-px flex-1 bg-[var(--line)]" />
      <span className="xs t3 select-none">{label ?? t("or")}</span>
      <span className="h-px flex-1 bg-[var(--line)]" />
    </div>
  );
}
