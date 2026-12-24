import Link from "next/link";
import { useTranslations } from "next-intl";
import { BrandMark } from "@/shared/components/layout/BrandMark";

/** Compact footer with brand mark, copyright and a 44px-tall back-to-top anchor. */
export function LandingFooter() {
  const t = useTranslations("landing.footer");

  return (
    <footer className="border-t border-[var(--line)]">
      <div className="flex flex-wrap items-center justify-between gap-4 max-w-[1200px] mx-auto px-5 sm:px-8 py-6">
        <div className="flex flex-wrap items-center gap-x-5 gap-y-2">
          <Link
            href="#top"
            className="inline-flex items-center gap-2 min-h-[44px] text-[14px] font-semibold text-[var(--fg)] no-underline"
          >
            <BrandMark size={20} />
            FaultLens
          </Link>
          <span className="text-[13px]" style={{ color: "var(--fg-3)" }}>
            {t("copyright", { year: new Date().getFullYear() })}
          </span>
        </div>

        <a
          href="#top"
          className="inline-flex items-center min-h-[44px] px-1 text-[13px] text-[var(--fg-2)] hover:text-[var(--fg)] no-underline hover:underline underline-offset-4 decoration-[var(--line-3)] transition-colors duration-[var(--t-1)]"
        >
          {t("backToTop")}
        </a>
      </div>
    </footer>
  );
}
