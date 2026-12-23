import { useTranslations } from "next-intl";

const SECURITY_ITEMS = ["secrets", "roles", "retention"] as const;

/**
 * Full-width landing band explaining data ownership, secret storage, roles, and retention.
 */
export function SecuritySection() {
  const t = useTranslations("landing.security");

  return (
    <section id="security" className="scroll-mt-20 border-y border-[var(--line)] bg-[var(--bg-2)]">
      <div className="max-w-[1200px] mx-auto px-5 sm:px-8 py-[clamp(72px,10vw,136px)] grid grid-cols-1 lg:grid-cols-12 gap-10 lg:gap-16 items-start">
        <div className="lg:col-span-5 lg:sticky lg:top-[112px]">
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

        <dl className="lg:col-span-7 m-0 divide-y divide-[var(--line)] border-t border-b border-[var(--line)]">
          {SECURITY_ITEMS.map((key) => (
            <div key={key} className="py-7 sm:py-8">
              <dt
                className="font-semibold tracking-[-0.02em] leading-[1.15] text-balance text-[clamp(22px,2.4vw,26px)] text-[var(--fg)]"
                style={{ fontFamily: "var(--font-gabarito), var(--font)" }}
              >
                {t(`${key}.title`)}
              </dt>
              <dd className="mt-2.5 mb-0 ml-0 text-[16px] leading-[1.6] max-w-[60ch] text-[var(--fg-2)]">
                {t(`${key}.body`)}
              </dd>
            </div>
          ))}
        </dl>
      </div>
    </section>
  );
}
