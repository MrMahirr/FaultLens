"use client";

import { useEffect } from "react";
import { useLocale } from "next-intl";
import { isLocale } from "@/i18n/config";
import { claimProfileLocale, hasExplicitLocale, useChangeLocale } from "@/shared/lib/locale";
import { useDefaultLanguageQuery } from "@/features/settings/api/useDefaultLanguage";
import { useProfileQuery } from "@/features/auth/api/useProfile";
import { useUserId } from "@/features/auth/hooks/useUserId";

/**
 * Keeps the UI language in step with the stored preferences:
 * 1. the signed-in user's profile `locale`, when they have chosen one (`null` means "not chosen"):
 *    applied a single time per user and tab after sign-in, so a language saved on another device
 *    follows the user here; later switches go through `useLocalePreference`, which saves them, so
 *    this never fights the language menu;
 * 2. otherwise the instance default (system_settings.language) until the user picks a language
 *    in the menu; the user's choice always wins.
 */
export function LocaleSync() {
  const locale = useLocale();
  const { change } = useChangeLocale();
  const { data } = useDefaultLanguageQuery();
  const userId = useUserId();
  const profile = useProfileQuery();

  const profileLocale = isLocale(profile.data?.locale) ? profile.data.locale : undefined;
  // While the profile of a signed-in user is loading, hold back the instance default so the
  // language does not flicker default -> profile.
  const profilePending = userId !== null && profile.isPending && profile.fetchStatus !== "idle";

  useEffect(() => {
    if (profileLocale && userId) {
      // A stored preference exists: it is applied once and the instance default never overrides it.
      if (claimProfileLocale(userId) && profileLocale !== locale) change(profileLocale);
      return;
    }
    if (profilePending) return;
    const target = data?.language;
    if (isLocale(target) && target !== locale && !hasExplicitLocale()) {
      change(target, { explicit: false });
    }
  }, [data?.language, locale, change, profileLocale, profilePending, userId]);

  return null;
}
