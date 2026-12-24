"use client";

import { useLocale, useTranslations } from "next-intl";
import { cn } from "@/shared/lib/utils";
import { SceneFrame } from "./SceneFrame";
import { CAUSE_DIFF } from "./storyData";
import styles from "./IncidentStory.module.css";

interface CauseSceneProps {
  time: string;
}

/**
 * Step 4 scene: plain-language root cause note, two-line config diff, fix suggestion, and confidence bar.
 */
export function CauseScene({ time }: CauseSceneProps) {
  const t = useTranslations("landing.story.cause");
  const locale = useLocale();
  const formattedConfidence = new Intl.NumberFormat(locale, {
    minimumFractionDigits: 2,
    maximumFractionDigits: 2,
  }).format(CAUSE_DIFF.confidence);

  return (
    <SceneFrame time={time} bodyClassName="justify-between gap-4 p-4 sm:p-6">
      <div className="flex min-w-0 flex-col gap-4">
        <div className="flex flex-col gap-1.5">
          <div className="text-[13px] font-medium text-[var(--fg-3)]">{t("causeLabel")}</div>
          <p className="m-0 text-[19px] font-medium leading-[1.35] text-[var(--fg)] sm:text-[22px]">
            {t("causeText")}
          </p>
        </div>

        <div className="min-w-0 overflow-hidden rounded-[10px] border border-[var(--line)] bg-[var(--sunken)] font-mono text-[12.5px] leading-[1.6] sm:text-[13px]">
          <div className={cn(styles.diffRemoved, "truncate px-3 py-1.5")}>{CAUSE_DIFF.removed}</div>
          <div className={cn(styles.diffAdded, "truncate px-3 py-1.5")}>{CAUSE_DIFF.added}</div>
        </div>

        <div className="flex flex-col gap-1">
          <div className="text-[13px] font-medium text-[var(--fg-3)]">{t("fixLabel")}</div>
          <p className="m-0 text-[15px] leading-[1.55] text-[var(--fg-2)]">{t("fixText")}</p>
        </div>
      </div>

      <div className="flex flex-col gap-2 border-t border-[var(--line)] pt-3.5">
        <div className="flex items-center justify-between gap-3 text-[13px]">
          <span className="font-medium text-[var(--fg-3)]">{t("confidence")}</span>
          <span className="font-semibold tabular-nums text-[var(--fg)]">{formattedConfidence}</span>
        </div>
        <div className="h-1.5 w-full overflow-hidden rounded-full bg-[var(--line)]">
          <div
            className="h-full rounded-full bg-[var(--ai)]"
            style={{ width: `${Math.round(CAUSE_DIFF.confidence * 100)}%` }}
          />
        </div>
      </div>
    </SceneFrame>
  );
}
