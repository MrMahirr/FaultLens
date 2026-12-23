"use client";

import { useEffect, useState } from "react";
import Link from "next/link";
import { useTranslations } from "next-intl";
import { LanguageMenu, ThemeMenu } from "@/shared/components/layout/PreferenceMenus";
import { BrandMark } from "@/shared/components/layout/BrandMark";
import { useAuthConfig } from "@/features/auth/api/useAuthConfig";

const SECTIONS = ["story", "sources", "security", "faq"] as const;

/**
 * Sticky, translucent top bar. Its hairline appears only after scrolling so the hero opens
 * cleanly; section links collapse below md and the secondary register link collapses below sm
 * with reserved grid space so the primary sign-in CTA never shifts.
 */
export function LandingHeader() {
  const t = useTranslations("landing.nav");
  const { data: authConfig } = useAuthConfig();
  const [scrolled, setScrolled] = useState(false);

  useEffect(() => {
    const onScroll = () => setScrolled(window.scrollY > 8);
    onScroll();
    window.addEventListener("scroll", onScroll, { passive: true });
    return () => window.removeEventListener("scroll", onScroll);
  }, []);

  return (
    <header
      className="sticky top-0 z-30 border-b backdrop-blur-[10px] transition-[border-color] duration-[var(--t-2)]"
      style={{
        background: "color-mix(in srgb, var(--bg) 84%, transparent)",
        borderColor: scrolled ? "var(--line)" : "transparent",
      }}
    >
      <div className="flex items-center justify-between gap-4 max-w-[1200px] mx-auto px-5 sm:px-8 h-16">
        <Link
          href="/"
          className="inline-flex items-center gap-2.5 min-h-[44px] text-[15px] font-semibold tracking-[-0.01em] text-[var(--fg)] no-underline shrink-0"
        >
          <BrandMark />
          FaultLens
        </Link>

        <nav className="hidden md:flex items-center gap-7" aria-label={t("label")}>
          {SECTIONS.map((id) => (
            <a
              key={id}
              href={`#${id}`}
              className="text-[14px] text-[var(--fg-2)] hover:text-[var(--fg)] no-underline hover:underline underline-offset-4 decoration-[var(--line-3)] transition-colors duration-[var(--t-1)]"
            >
              {t(id)}
            </a>
          ))}
        </nav>

        <div className="flex items-center flex-nowrap gap-1.5 shrink-0">
          <LanguageMenu />
          <ThemeMenu />
          <span className="hidden sm:inline-grid">
            <span
              aria-hidden="true"
              className="btn btn-sm invisible pointer-events-none select-none col-start-1 row-start-1"
            >
              {t("register")}
            </span>
            {authConfig?.registrationEnabled && (
              <Link
                href="/register"
                className="btn btn-sm col-start-1 row-start-1 animate-[fade_var(--t-2)_ease-out]"
              >
                {t("register")}
              </Link>
            )}
          </span>
          <Link href="/login" className="btn btn-sm btn-primary min-h-[44px] sm:min-h-0">
            {t("login")}
          </Link>
        </div>
      </div>
    </header>
  );
}
