"use client";

import { useLocale, useTranslations } from "next-intl";
import { cn } from "@/shared/lib/utils";
import { SceneFrame } from "./SceneFrame";
import { INCIDENT_TOTAL_LINES, RAW_LOG_ROWS, type RawLogEntry } from "./storyData";
import styles from "./IncidentStory.module.css";

const LEVEL_COLOR: Record<RawLogEntry["level"], string> = {
  INFO: "text-[var(--sev-info)]",
  WARN: "text-[var(--sev-warn)]",
  ERROR: "text-[var(--sev-error)]",
};

interface LinesSceneProps {
  time: string;
}

/**
 * Step 1 scene: dense stream of raw log lines with the 1-minute counter plate anchored at bottom-left.
 */
export function LinesScene({ time }: LinesSceneProps) {
  const t = useTranslations("landing.story.lines");
  const locale = useLocale();
  const formattedCount = new Intl.NumberFormat(locale).format(INCIDENT_TOTAL_LINES);

  return (
    <SceneFrame time={time} bodyClassName="bg-[var(--sunken)]">
      <div className="flex min-h-0 min-w-0 flex-1 flex-col gap-1.5 overflow-hidden px-4 py-3 font-mono text-[11.5px] leading-[1.45]">
        {RAW_LOG_ROWS.map((row, idx) => (
          <div key={`${row.time}-${idx}`} className="flex min-w-0 items-baseline gap-2.5">
            <span className={cn(styles.logTime, "shrink-0 tabular-nums text-[var(--fg-4)]")}>
              {row.time}
            </span>
            <span className={cn("w-10 shrink-0 font-semibold", LEVEL_COLOR[row.level])}>
              {row.level}
            </span>
            <span
              className={cn(
                "min-w-0 truncate",
                row.level === "ERROR" ? "text-[var(--fg-2)]" : "text-[var(--fg-3)]",
              )}
            >
              {row.message}
            </span>
          </div>
        ))}
      </div>

      <div className="absolute bottom-4 left-4 max-w-[calc(100%-32px)] rounded-[12px] border border-[var(--line-2)] bg-[var(--surface)] px-4 py-3.5 sm:px-5 sm:py-4">
        <div className={cn(styles.counterNumber, "text-[var(--fg)]")}>{formattedCount}</div>
        <div className="mt-1.5 text-[14px] leading-[1.3] text-[var(--fg-2)]">{t("counter")}</div>
      </div>
    </SceneFrame>
  );
}
