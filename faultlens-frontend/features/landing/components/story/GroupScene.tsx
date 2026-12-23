"use client";

import { useLocale, useTranslations } from "next-intl";
import { cn } from "@/shared/lib/utils";
import { SceneFrame } from "./SceneFrame";
import { ERROR_GROUPS } from "./storyData";
import styles from "./IncidentStory.module.css";

interface GroupSceneProps {
  time: string;
}

const MAX_COUNT = ERROR_GROUPS[0].count;

/**
 * Step 2 scene: three merged error groups weighted by frequency so the dominant failure stands out.
 */
export function GroupScene({ time }: GroupSceneProps) {
  const t = useTranslations("landing.story.group");
  const locale = useLocale();
  const numberFormat = new Intl.NumberFormat(locale);

  return (
    <SceneFrame time={time} bodyClassName="justify-center px-4 py-3 sm:px-6 sm:py-4">
      <div className="flex min-w-0 flex-col divide-y divide-[var(--line)]">
        {ERROR_GROUPS.map((group) => {
          const pct = Math.max(1.4, (group.count / MAX_COUNT) * 100);
          const formattedCount = numberFormat.format(group.count);
          const isPrimary = group.weight === "primary";
          const isSecondary = group.weight === "secondary";

          return (
            <div
              key={group.id}
              className={cn(
                "min-w-0 first:pt-1 last:pb-1",
                isPrimary && "py-5",
                isSecondary && "py-4",
                !isPrimary && !isSecondary && "py-3.5",
              )}
            >
              <div className="flex flex-wrap items-center justify-between gap-2">
                <div className="flex items-center gap-2">
                  <span
                    className={cn(
                      "inline-flex items-center rounded-[5px] px-1.5 py-0.5 font-mono text-[11px] font-semibold",
                      group.severity === "ERROR" ? styles.sevBadgeError : styles.sevBadgeWarn,
                    )}
                  >
                    {group.severity}
                  </span>
                  {group.isNew && (
                    <span className="inline-flex items-center rounded-[5px] bg-[var(--signal-soft)] px-2 py-0.5 text-[11.5px] font-medium text-[var(--signal-ink)]">
                      {t("new")}
                    </span>
                  )}
                </div>

                <span
                  className={cn(
                    "tabular-nums",
                    isPrimary && "text-[14px] font-semibold text-[var(--fg)]",
                    isSecondary && "text-[13px] font-medium text-[var(--fg-2)]",
                    !isPrimary && !isSecondary && "text-[12px] font-medium text-[var(--fg-3)]",
                  )}
                >
                  {t("times", { count: formattedCount })}
                </span>
              </div>

              <div
                className={cn(
                  "mt-2 break-words font-mono leading-[1.4]",
                  isPrimary && "text-[14px] font-medium text-[var(--fg)] sm:text-[15px]",
                  isSecondary && "text-[13px] text-[var(--fg-2)] sm:text-[13.5px]",
                  !isPrimary && !isSecondary && "text-[12px] text-[var(--fg-3)]",
                )}
              >
                {group.message}
              </div>

              <div
                className={cn(
                  "mt-3 w-full overflow-hidden rounded-full bg-[var(--bg-2)]",
                  isPrimary ? "h-2.5" : "h-1.5",
                )}
              >
                <div
                  className={cn(
                    "h-full rounded-full",
                    group.severity === "ERROR" ? "bg-[var(--sev-error)]" : "bg-[var(--sev-warn)]",
                  )}
                  style={{
                    width: `${pct}%`,
                    minWidth: isPrimary ? undefined : isSecondary ? "18px" : "10px",
                  }}
                />
              </div>
            </div>
          );
        })}
      </div>
    </SceneFrame>
  );
}
