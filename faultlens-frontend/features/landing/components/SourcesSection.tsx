import { useTranslations } from "next-intl";
import { SourcePicker } from "./SourcePicker";

/**
 * Landing section introducing supported log sources and what each one needs to connect.
 */
export function SourcesSection() {
  const t = useTranslations("landing.sources");

  return (
    <section
      id="sources"
      className="scroll-mt-20 max-w-[1200px] mx-auto px-5 sm:px-8 py-[clamp(72px,10vw,136px)]"
    >
      <div className="mb-10 sm:mb-12">
        <h2
          className="m-0 font-semibold tracking-[-0.02em] leading-[1.05] text-balance text-[clamp(30px,4vw,48px)] text-[var(--fg)]"
          style={{ fontFamily: "var(--font-gabarito), var(--font)" }}
        >
          {t("title")}
        </h2>
        <p className="mt-4 mb-0 text-[17px] leading-[1.6] max-w-[60ch] text-[var(--fg-2)]">
          {t("lead")}
        </p>
      </div>

      <SourcePicker />

      <p className="mt-6 mb-0 text-[14px] leading-[1.55] max-w-[60ch] text-[var(--fg-3)]">
        {t("note")}
      </p>
    </section>
  );
}
