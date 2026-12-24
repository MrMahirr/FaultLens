"use client";

import { useCallback } from "react";
import { useLocale } from "next-intl";

/**
 * Picks the language of a text the backend wrote in both (alarms, rule analyses): Turkish is always
 * there, English only for texts that have one (not for AI answers or rows of earlier versions).
 */
export function useLocalizedText() {
  const locale = useLocale();
  return useCallback(
    <T extends string | undefined>(turkish: T, english?: string | null): T | string =>
      locale === "en" && english ? english : turkish,
    [locale],
  );
}
