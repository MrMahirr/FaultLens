"use client";

import { useRef } from "react";
import Link from "next/link";
import { useTranslations } from "next-intl";
import { LandingRegisterLink } from "./LandingRegisterLink";
import { LensWall } from "./LensWall";

/**
 * Full-bleed hero anchored by the log wall and moving lens.
 * On desktop (>=1024px) the wall spans the whole section behind the left-aligned copy;
 * on smaller screens the copy stacks cleanly above a 340px wall block.
 */
export function LandingHero() {
  const t = useTranslations("landing.hero");
  const sectionRef = useRef<HTMLElement>(null);

  return (
    <section
      ref={sectionRef}
      className="relative overflow-x-clip border-b border-[var(--line)] lg:min-h-[max(560px,min(calc(100svh-64px),820px))] lg:flex lg:items-center"
    >
      <div className="relative z-10 w-full max-w-[1200px] mx-auto px-5 sm:px-8 py-14 sm:py-20 lg:py-24">
        <div className="flex flex-col items-start gap-6 max-w-[540px] lg:max-w-[min(44vw,560px)] min-w-0">
          <h1
            className="m-0 font-bold tracking-[-0.02em] leading-[1.04] [text-wrap:balance] max-w-[12.5ch]"
            style={{
              fontFamily: "var(--font-gabarito), var(--font)",
              fontSize: "clamp(42px, 5.4vw, 78px)",
              color: "var(--fg)",
            }}
          >
            {t("title")}
          </h1>

          <p
            className="m-0 text-[16px] sm:text-[17px] leading-[1.6] max-w-[48ch]"
            style={{ color: "var(--fg-2)" }}
          >
            {t("lead")}
          </p>

          <div className="flex flex-wrap items-center gap-3 pt-1">
            <Link href="/login" className="btn btn-primary h-12 px-6 text-[15px]">
              {t("cta")}
            </Link>
            <LandingRegisterLink className="btn h-12 px-5 text-[15px]" />
            <a href="#story" className="btn h-12 px-5 text-[15px]">
              {t("cta2")}
            </a>
          </div>
        </div>
      </div>

      <LensWall sectionRef={sectionRef} />
    </section>
  );
}
