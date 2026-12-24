"use client";

import { useCallback } from "react";
import { useTranslations } from "next-intl";
import type { Alarm } from "../types/alarm.types";

/**
 * The name to show for an alarm. A rule alarm has the name its author gave it; the built-in one is
 * stored under a fixed Turkish name and is named in the interface language.
 */
export function useAlarmName() {
  const t = useTranslations("alarms");
  return useCallback(
    ({ ruleId, ruleName }: Pick<Alarm, "ruleId" | "ruleName">) =>
      ruleId === "AI_ANALYSIS" ? t("builtIn.AI_ANALYSIS") : ruleName,
    [t],
  );
}
