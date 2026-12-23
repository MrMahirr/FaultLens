import { useTranslations } from "next-intl";
import styles from "./FaqSection.module.css";

const FAQ_KEYS = ["log", "code", "ai", "back", "team"] as const;

/**
 * Native details/summary FAQ section; complete and interactive before hydration.
 */
export function FaqSection() {
  const t = useTranslations("landing.faq");

  return (
    <section
      id="faq"
      className="scroll-mt-20 max-w-[1200px] mx-auto px-5 sm:px-8 py-[clamp(72px,10vw,136px)]"
    >
      <div className="grid grid-cols-1 lg:grid-cols-12 gap-10 lg:gap-12 items-start">
        <div className="lg:col-span-4">
          <h2
            className="m-0 font-semibold tracking-[-0.02em] leading-[1.05] text-balance text-[clamp(30px,4vw,48px)] text-[var(--fg)]"
            style={{ fontFamily: "var(--font-gabarito), var(--font)" }}
          >
            {t("title")}
          </h2>
        </div>

        <div className={`lg:col-span-8 ${styles.list}`}>
          {FAQ_KEYS.map((key) => (
            <details key={key} open={key === "log" || undefined} className={styles.item}>
              <summary className={styles.summary}>
                <span>{t(`${key}.q`)}</span>
                <span className={styles.icon} aria-hidden="true" />
              </summary>
              <p className={styles.answer}>{t(`${key}.a`)}</p>
            </details>
          ))}
        </div>
      </div>
    </section>
  );
}
