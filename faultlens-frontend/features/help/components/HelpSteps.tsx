"use client";

import { useId } from "react";
import { Play } from "lucide-react";
import { useTranslations } from "next-intl";
import { cn } from "@/shared/lib/utils";
import { useHelpTopic } from "../hooks/useHelpTopic";
import { formatMediaTime } from "../lib/media";
import { HELP_TOPICS } from "../lib/topics";
import type { HelpMediaChapter, HelpTopicId } from "../types/help.types";

export interface HelpStepsProps {
  topic: HelpTopicId;
  activeStep: string | null;
  chapters?: readonly HelpMediaChapter[];
  onSelect?: (stepId: string) => void;
}

/**
 * Numbered walkthrough steps for a help topic. Without `onSelect`, steps render as plain text;
 * with `onSelect`, each step becomes a button that jumps the media player to that step.
 */
export function HelpSteps({ topic, activeStep, chapters, onSelect }: HelpStepsProps) {
  const t = useTranslations("help.ui");
  const headingId = useId();
  const listId = useId();
  const topicMeta = HELP_TOPICS[topic];
  const topicText = useHelpTopic(topic);

  if (!topicMeta || topicMeta.steps.length === 0) return null;

  const chapterStartByStep = new Map<string, number>();
  if (chapters) {
    for (const chapter of chapters) {
      if (!chapterStartByStep.has(chapter.step)) {
        chapterStartByStep.set(chapter.step, chapter.startMs);
      }
    }
  }

  return (
    <section aria-labelledby={headingId} className="stack gap-2.5">
      <h3 id={headingId} className="h3 text-text-primary">
        {t("stepsHeading")}
      </h3>
      <ol className="m-0 flex list-none flex-col gap-1.5 p-0">
        {topicMeta.steps.map((stepId, index) => {
          const step = topicText.steps[stepId];
          if (!step) return null;
          const isActive = activeStep === stepId;
          const startMs = chapterStartByStep.get(stepId);
          const isSelectable =
            Boolean(onSelect) && (chapters === undefined || startMs !== undefined);
          const bodyId = `${listId}-${stepId}-body`;
          const timeId = `${listId}-${stepId}-time`;
          const describedBy = startMs === undefined ? bodyId : `${bodyId} ${timeId}`;

          const content = (
            <>
              <span
                aria-hidden="true"
                className={cn(
                  "mt-0.5 inline-flex size-5 shrink-0 items-center justify-center rounded-full border text-xs font-medium tabular-nums",
                  isActive
                    ? "border-accent bg-accent-glow text-accent"
                    : "border-border-strong text-text-muted",
                )}
              >
                {index + 1}
              </span>
              <span className="min-w-0 flex-1">
                <span className="block small font-medium leading-snug text-text-primary">
                  {step.title}
                </span>
                <span
                  id={bodyId}
                  className="mt-0.5 block small leading-relaxed text-text-secondary"
                >
                  {step.body}
                </span>
              </span>
              {(startMs !== undefined || isSelectable) && (
                <span className="mt-0.5 flex shrink-0 items-center gap-1.5">
                  {startMs !== undefined && (
                    <span id={timeId} className="mono text-xs tabular-nums text-text-muted">
                      {formatMediaTime(startMs)}
                    </span>
                  )}
                  {isSelectable && (
                    <Play
                      size={12}
                      aria-hidden="true"
                      className={cn(isActive ? "text-accent" : "text-text-faint")}
                    />
                  )}
                </span>
              )}
            </>
          );

          const itemClasses = cn(
            "flex w-full items-start gap-2.5 rounded-r-[var(--r-sm)] border-l-[3px] py-2 pl-2.5 pr-3 text-left",
            isActive ? "bg-bg-glass" : "bg-transparent",
          );
          const itemStyle = {
            borderLeftColor: isActive ? "var(--signal-ink)" : "transparent",
          };

          if (isSelectable && onSelect) {
            return (
              <li key={stepId}>
                <button
                  type="button"
                  onClick={() => onSelect(stepId)}
                  aria-label={t("playFromStep", { step: step.title })}
                  aria-describedby={describedBy}
                  aria-current={isActive ? "step" : undefined}
                  style={itemStyle}
                  className={cn(
                    itemClasses,
                    "cursor-pointer hover:bg-bg-glass",
                    "[@media(max-width:760px)]:min-h-[44px]",
                  )}
                >
                  {content}
                </button>
              </li>
            );
          }

          return (
            <li
              key={stepId}
              aria-current={isActive ? "step" : undefined}
              style={itemStyle}
              className={itemClasses}
            >
              {content}
            </li>
          );
        })}
      </ol>
    </section>
  );
}
