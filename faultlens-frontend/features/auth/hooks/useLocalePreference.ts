"use client";

import { useCallback, useState } from "react";
import { useLocale } from "next-intl";
import toast from "react-hot-toast";
import { useChangeLocale } from "@/shared/lib/locale";
import { DEFAULT_LOCALE, isLocale, type Locale } from "@/i18n/config";
import trSettings from "@/messages/tr/settings.json";
import enSettings from "@/messages/en/settings.json";
import { useAuthStore } from "@/features/auth/store/auth.store";
import { useProfileQuery, useUpdateProfileMutation } from "@/features/auth/api/useProfile";

export type LocaleSaveOutcome = "saved" | "failed";

const OUTCOME_MESSAGES: Record<Locale, Record<LocaleSaveOutcome, string>> = {
  tr: {
    saved: trSettings.settings.account.language.saved,
    failed: trSettings.settings.account.language.failed,
  },
  en: {
    saved: enSettings.settings.account.language.saved,
    failed: enSettings.settings.account.language.failed,
  },
};

/** The language-preference feedback in `locale` (the toast must speak the language it announces). */
function outcomeMessage(locale: Locale, outcome: LocaleSaveOutcome): string {
  return OUTCOME_MESSAGES[locale][outcome];
}

/**
 * The single way to pick a UI language while signed in: applies it to the UI immediately (cookie +
 * re-render, same mechanism as the top-bar switcher) and saves it as the profile `locale` (only
 * the locale is sent), so the top bar, Appearance and Account settings never disagree.
 *
 * When the profile cannot be saved the UI goes back to the previous language, so what is shown
 * always matches what is stored; the failure is announced in that restored language.
 * `select` resolves to `false` in that case.
 */
export function useLocalePreference() {
  const uiLocale = useLocale();
  const { change, pending } = useChangeLocale();
  const updateProfile = useUpdateProfileMutation();
  const profile = useProfileQuery();
  const storedLocale = profile.data?.locale;
  const [outcome, setOutcome] = useState<LocaleSaveOutcome | null>(null);

  const select = useCallback(
    async (next: Locale): Promise<boolean> => {
      // A user who never chose (stored locale null) can still save the language on screen.
      if (next === uiLocale && storedLocale !== null) return true;
      const previous: Locale = isLocale(uiLocale) ? uiLocale : DEFAULT_LOCALE;
      change(next);
      if (!useAuthStore.getState().user) return true;

      try {
        await updateProfile.mutateAsync({ locale: next });
      } catch {
        change(previous);
        setOutcome("failed");
        toast.error(outcomeMessage(previous, "failed"));
        return false;
      }
      setOutcome("saved");
      toast.success(outcomeMessage(next, "saved"));
      return true;
    },
    [change, storedLocale, uiLocale, updateProfile],
  );

  return { select, pending, saving: updateProfile.isPending, outcome };
}
