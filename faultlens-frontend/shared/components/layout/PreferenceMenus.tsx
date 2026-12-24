"use client";

import { useLocale, useTranslations } from "next-intl";
import { Languages, Palette } from "lucide-react";
import { Dropdown } from "@/shared/components/ui/Dropdown";
import { ThemeSwatch } from "@/shared/components/ui/ThemeSwatch";
import { useTheme } from "@/shared/hooks/useTheme";
import { useChangeLocale } from "@/shared/lib/locale";
import { LOCALES, type Locale } from "@/i18n/config";
import { THEMES, type ThemeId } from "@/shared/lib/theme";

interface LanguageMenuProps {
  /** Replaces the default switch-the-UI behaviour (e.g. to also save the profile locale). */
  onSelectLocale?: (locale: Locale) => void;
}

/** Language switcher (tr/en); a pick here is the user's explicit choice. */
export function LanguageMenu({ onSelectLocale }: LanguageMenuProps = {}) {
  const t = useTranslations("shell");
  const locale = useLocale();
  const { change } = useChangeLocale();

  return (
    <Dropdown
      label={t("language")}
      trigger={
        <button type="button" className="btn btn-ghost btn-sm gap-1.5" aria-label={t("language")}>
          <Languages size={15} aria-hidden="true" />
          <span className="mono xs uppercase">{locale}</span>
        </button>
      }
      items={LOCALES.map((l) => ({ value: l, label: t(`languages.${l}`), checked: l === locale }))}
      onSelect={(value) => {
        const next = value as Locale;
        if (onSelectLocale) onSelectLocale(next);
        else change(next);
      }}
    />
  );
}

/** Theme picker: lists all independent themes with a colour swatch preview. */
export function ThemeMenu() {
  const t = useTranslations("shell");
  const { theme, setTheme } = useTheme();

  return (
    <Dropdown
      label={t("theme")}
      trigger={
        <button type="button" className="btn btn-ghost btn-sm btn-icon" aria-label={t("theme")}>
          <Palette size={16} aria-hidden="true" />
        </button>
      }
      items={THEMES.map((id) => ({
        value: id,
        icon: <ThemeSwatch theme={id} size="sm" />,
        label: t(`themes.${id}`),
        checked: theme === id,
      }))}
      onSelect={(value) => setTheme(value as ThemeId)}
    />
  );
}
