"use client";

import { useTranslations } from "next-intl";
import { cn } from "@/shared/lib/utils";
import { SceneFrame } from "./SceneFrame";
import { DEPLOY_RELEASE_INDEX, DEPLOY_SERIES } from "./storyData";

interface DeploySceneProps {
  time: string;
}

const RELEASE_LEFT_PCT = (DEPLOY_RELEASE_INDEX / DEPLOY_SERIES.length) * 100;

/**
 * Step 3 scene: 30-minute error bar chart with a release needle at 02:12 showing the spike two minutes later.
 */
export function DeployScene({ time }: DeploySceneProps) {
  const t = useTranslations("landing.story.deploy");

  return (
    <SceneFrame time={time} bodyClassName="justify-between gap-4 p-4 sm:p-6">
      <div className="text-[14px] font-medium text-[var(--fg-2)]">{t("chart")}</div>

      <div className="flex min-h-0 flex-1 flex-col">
        {/* Definite height on phones and flex-1 on desktop so percentage bar heights always resolve. */}
        <div className="relative h-[220px] w-full border-b border-[var(--line)] lg:h-auto lg:min-h-0 lg:flex-1">
          {/* Vertical release marker at 02:12 ending cleanly at the axis line. */}
          <div
            className="pointer-events-none absolute inset-y-0 z-10 w-[2px] bg-[var(--signal-ink)]"
            style={{ left: `${RELEASE_LEFT_PCT}%` }}
          />
          <div
            className="pointer-events-none absolute top-0 z-10 max-w-[65%] truncate rounded-[6px] border border-[var(--signal-ink)] bg-[var(--surface)] px-2.5 py-1 text-[12px] font-medium text-[var(--signal-ink)]"
            style={{ right: `calc(${100 - RELEASE_LEFT_PCT}% + 8px)` }}
          >
            {t("release")}
          </div>

          <div className="absolute inset-x-0 top-10 bottom-1 flex items-end gap-[2px] sm:gap-[3px]">
            {DEPLOY_SERIES.map((point) => (
              <div key={point.minute} className="flex h-full min-w-0 flex-1 items-end">
                <div
                  className={cn(
                    "w-full rounded-t-[2px]",
                    point.isSpike ? "bg-[var(--crit)]" : "bg-[var(--line-3)]",
                  )}
                  style={{
                    height: point.isSpike ? `${point.value}%` : `${Math.max(2, point.value * 2)}%`,
                  }}
                />
              </div>
            ))}
          </div>
        </div>

        <div className="relative mt-2.5 h-4 shrink-0 font-mono text-[11.5px] tabular-nums text-[var(--fg-3)]">
          <span className="absolute left-0 top-0">{DEPLOY_SERIES[0].minute}</span>
          <span
            className="absolute top-0 -translate-x-full pr-1 font-medium text-[var(--signal-ink)] sm:-translate-x-1/2 sm:pr-0"
            style={{ left: `${RELEASE_LEFT_PCT}%` }}
          >
            {DEPLOY_SERIES[DEPLOY_RELEASE_INDEX].minute}
          </span>
          <span className="absolute right-0 top-0">
            {DEPLOY_SERIES[DEPLOY_SERIES.length - 1].minute}
          </span>
        </div>
      </div>
    </SceneFrame>
  );
}
