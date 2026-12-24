"use client";

import { useTranslations } from "next-intl";
import type { SourceMessageCode } from "../lib/sourceErrors";

/** Localized texts of the source error codes. */
export function useSourceErrorMessages(): Record<SourceMessageCode, string> {
  const t = useTranslations("sources.errors");
  return {
    SOURCE_TYPE_NOT_ALLOWED: t("SOURCE_TYPE_NOT_ALLOWED"),
    SSH_TARGET_NOT_ALLOWED: t("SSH_TARGET_NOT_ALLOWED"),
    SOURCE_CHANGED: t("SOURCE_CHANGED"),
    QUOTA_EXCEEDED: t("QUOTA_EXCEEDED"),
  };
}
