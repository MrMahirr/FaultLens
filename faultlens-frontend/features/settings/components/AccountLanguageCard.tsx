"use client";

import { useLocale, useTranslations } from "next-intl";
import { Languages } from "lucide-react";
import { DropdownSelect } from "@/shared/components/ui/Dropdown";
import { DEFAULT_LOCALE, LOCALES, isLocale, type Locale } from "@/i18n/config";
import { useLocalePreference } from "@/features/auth/hooks/useLocalePreference";

/**
 * Language selector (`tr` / `en`). It always shows the language the UI is actually in, so it can
 * never disagree with the top-bar switcher; a pick is applied at once and saved to the profile
 * (`useLocalePreference`), and rolled back with an error when the save fails.
 */
export function AccountLanguageCard() {
  const t = useTranslations("settings.account.language");
  const tShell = useTranslations("shell");
  const uiLocale = useLocale();
  const { select, pending, saving, outcome } = useLocalePreference();

  const currentLocale: Locale = isLocale(uiLocale) ? uiLocale : DEFAULT_LOCALE;

  const handleSelect = (nextValue: string) => {
    if (!isLocale(nextValue)) return;
    void select(nextValue);
  };

  return (
    <section className="card" aria-labelledby="account-language-title">
      <div className="panel-h">
        <h3 id="account-language-title" className="h3 row">
          <Languages size={15} className="t3" aria-hidden="true" />
          {t("title")}
        </h3>
      </div>

      <div className="p-4 stack gap-3">
        <p className="xs t3">{t("subtitle")}</p>

        <DropdownSelect
          label={t("label")}
          value={currentLocale}
          disabled={saving || pending}
          className="max-w-xs"
          options={LOCALES.map((loc) => ({
            value: loc,
            label: tShell(`languages.${loc}`),
          }))}
          onChange={handleSelect}
        />

        <span className="sr" role="status" aria-live="polite" aria-atomic="true">
          {outcome ? t(outcome) : ""}
        </span>
      </div>
    </section>
  );
}
