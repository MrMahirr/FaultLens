"use client";

import Link from "next/link";
import { useTranslations } from "next-intl";
import { useAuthConfig } from "@/features/auth/api/useAuthConfig";

interface LandingRegisterLinkProps {
  className?: string;
}

/**
 * Renders the "Create account" / "Kayıt ol" CTA on the public landing page only when
 * `GET /auth/config` reports `registrationEnabled: true`. Renders nothing while loading or on
 * error to avoid layout jump or dead links on closed instances.
 */
export function LandingRegisterLink({ className }: LandingRegisterLinkProps) {
  const t = useTranslations("landing.nav");
  const { data: authConfig } = useAuthConfig();

  if (!authConfig?.registrationEnabled) return null;

  return (
    <Link href="/register" className={className}>
      {t("register")}
    </Link>
  );
}
