"use client";

import type { UseFormRegisterReturn } from "react-hook-form";
import { useTranslations } from "next-intl";
import { Input } from "@/shared/components/ui/Input";

interface OnboardingUsernameSectionProps {
  register: UseFormRegisterReturn;
  error?: string;
}

/** Username input rendered on the onboarding screen when the user's profile was loaded. */
export function OnboardingUsernameSection({ register, error }: OnboardingUsernameSectionProps) {
  const t = useTranslations("workspaces.onboarding");

  return (
    <Input
      label={t("username")}
      hint={t("usernameHint")}
      autoComplete="username"
      autoCapitalize="none"
      spellCheck={false}
      required
      error={error}
      {...register}
    />
  );
}
