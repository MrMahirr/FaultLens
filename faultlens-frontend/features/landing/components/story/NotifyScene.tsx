"use client";

import { Check } from "lucide-react";
import { useTranslations } from "next-intl";
import { SceneFrame } from "./SceneFrame";
import { NOTIFY_CHANNELS } from "./storyData";

interface NotifySceneProps {
  time: string;
}

/**
 * Step 5 scene: alert message, four delivered notification channels, and assignee confirmation.
 */
export function NotifyScene({ time }: NotifySceneProps) {
  const t = useTranslations("landing.story.notify");

  return (
    <SceneFrame time={time} bodyClassName="justify-between gap-4 p-4 sm:p-6">
      <div className="flex min-w-0 flex-col gap-4">
        <div className="flex items-start gap-3 rounded-[12px] border border-[var(--line-2)] bg-[var(--sunken)] p-4">
          <span className="mt-1.5 h-2.5 w-2.5 shrink-0 rounded-full bg-[var(--crit)]" />
          <div className="min-w-0 text-[16px] font-medium leading-[1.35] text-[var(--fg)] sm:text-[17px]">
            {t("alert")}
          </div>
        </div>

        <ul className="m-0 flex list-none flex-col divide-y divide-[var(--line)] p-0">
          {NOTIFY_CHANNELS.map((channel) => {
            const name = "translationKey" in channel ? t(channel.translationKey) : channel.label;
            return (
              <li
                key={channel.id}
                className="flex items-center justify-between gap-3 py-2.5 text-[14px]"
              >
                <span className="font-medium text-[var(--fg)]">{name}</span>
                <span className="inline-flex shrink-0 items-center gap-1.5 text-[13px] font-medium text-[var(--ok)]">
                  <Check size={15} strokeWidth={2.2} aria-hidden="true" />
                  {t("sent")}
                </span>
              </li>
            );
          })}
        </ul>
      </div>

      <div className="flex items-center gap-3 border-t border-[var(--line)] pt-3.5">
        <span className="grid h-8 w-8 shrink-0 place-items-center rounded-full border border-[var(--line-2)] bg-[var(--signal-soft)] text-[13px] font-semibold text-[var(--signal-ink)]">
          D
        </span>
        <span className="text-[14px] font-medium text-[var(--fg)]">{t("taken")}</span>
      </div>
    </SceneFrame>
  );
}
