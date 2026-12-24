import Link from "next/link";
import { useTranslations } from "next-intl";
import { LandingRegisterLink } from "./LandingRegisterLink";

/**
 * Full-width quiet closing band in the theme's primary surface with a cropped lens circle
 * echoing the hero motif on the right edge.
 */
export function LandingClosing() {
  const t = useTranslations("landing.cta");

  return (
    <section
      className="relative overflow-hidden py-[clamp(72px,10vw,136px)]"
      style={{ background: "var(--primary-bg)", color: "var(--primary-fg)" }}
    >
      {/* Large cropped circle outline repeating the lens motif in currentColor on desktop. */}
      <div
        aria-hidden="true"
        className="pointer-events-none hidden lg:block absolute right-[-220px] top-1/2 -translate-y-1/2 w-[600px] h-[600px] rounded-full border-2 border-current opacity-[0.16]"
      />

      <div className="relative z-10 max-w-[1200px] mx-auto px-5 sm:px-8">
        <div className="flex flex-col items-start gap-5 max-w-[680px]">
          <h2
            className="m-0 font-bold tracking-[-0.02em] leading-[1.05] [text-wrap:balance] max-w-[15ch]"
            style={{
              fontFamily: "var(--font-gabarito), var(--font)",
              fontSize: "clamp(36px, 5.5vw, 72px)",
              color: "inherit",
            }}
          >
            {t("title")}
          </h2>

          <p className="m-0 text-[17px] leading-[1.6] max-w-[48ch] opacity-85">{t("body")}</p>

          <div className="flex flex-wrap items-center gap-3 pt-2">
            <Link
              href="/login"
              className="btn h-12 px-6 text-[15px] border-0 hover:opacity-90"
              style={{
                background: "var(--primary-fg)",
                color: "var(--primary-bg)",
              }}
            >
              {t("button")}
            </Link>
            <LandingRegisterLink className="btn h-12 px-5 text-[15px] bg-transparent text-current border-[color-mix(in_srgb,currentColor_45%,transparent)] hover:bg-[color-mix(in_srgb,currentColor_12%,transparent)] hover:border-current" />
          </div>
        </div>
      </div>
    </section>
  );
}
