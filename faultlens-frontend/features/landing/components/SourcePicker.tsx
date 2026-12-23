"use client";

import { useId, useState, type KeyboardEvent } from "react";
import { useTranslations } from "next-intl";
import styles from "./SourcePicker.module.css";

const SOURCE_KEYS = ["docker", "kubernetes", "ssh", "file", "http"] as const;
type SourceKey = (typeof SOURCE_KEYS)[number];

/**
 * Interactive log-source selector (WAI-ARIA tabs with roving tabindex and
 * fixed-height panel stack so switching never shifts the page).
 */
export function SourcePicker() {
  const t = useTranslations("landing.sources");
  const baseId = useId();
  const [selected, setSelected] = useState<SourceKey>("docker");

  function handleKeyDown(e: KeyboardEvent<HTMLDivElement>) {
    const current = SOURCE_KEYS.indexOf(selected);
    let next = current;

    if (e.key === "ArrowDown" || e.key === "ArrowRight") {
      next = (current + 1) % SOURCE_KEYS.length;
    } else if (e.key === "ArrowUp" || e.key === "ArrowLeft") {
      next = (current - 1 + SOURCE_KEYS.length) % SOURCE_KEYS.length;
    } else if (e.key === "Home") {
      next = 0;
    } else if (e.key === "End") {
      next = SOURCE_KEYS.length - 1;
    } else {
      return;
    }

    e.preventDefault();
    setSelected(SOURCE_KEYS[next]);
    e.currentTarget.querySelectorAll<HTMLButtonElement>('[role="tab"]')[next]?.focus();
  }

  return (
    <div className={styles.layout}>
      <div
        role="tablist"
        aria-label={t("label")}
        onKeyDown={handleKeyDown}
        className={styles.tablist}
      >
        {SOURCE_KEYS.map((key) => {
          const active = selected === key;
          return (
            <button
              key={key}
              id={`${baseId}-tab-${key}`}
              type="button"
              role="tab"
              aria-selected={active}
              aria-controls={`${baseId}-panel-${key}`}
              tabIndex={active ? 0 : -1}
              onClick={() => setSelected(key)}
              className={styles.tab}
            >
              {t(`${key}.name`)}
            </button>
          );
        })}
      </div>

      <div className={styles.panelFrame}>
        {SOURCE_KEYS.map((key) => {
          const active = selected === key;
          return (
            <div
              key={key}
              id={`${baseId}-panel-${key}`}
              role="tabpanel"
              aria-labelledby={`${baseId}-tab-${key}`}
              data-active={active}
              inert={!active}
              // Inline visibility keeps inactive panels out of the accessibility tree in jsdom too.
              style={active ? undefined : { visibility: "hidden" }}
              className={styles.panel}
            >
              <p className={styles.body}>{t(`${key}.body`)}</p>

              <div className={styles.needsBlock}>
                <p className={styles.needsLabel}>{t("needs")}</p>
                <p className={styles.needsText}>{t(`${key}.needs`)}</p>
              </div>

              <div className={styles.exampleBox}>
                <code>{t(`${key}.example`)}</code>
              </div>
            </div>
          );
        })}
      </div>
    </div>
  );
}
