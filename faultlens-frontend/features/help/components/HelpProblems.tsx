"use client";

import { useId, useState } from "react";
import { ChevronRight } from "lucide-react";
import { useTranslations } from "next-intl";
import { useMotionAllowed } from "@/shared/hooks/useMotionAllowed";
import { cn } from "@/shared/lib/utils";
import { useHelpTopic } from "../hooks/useHelpTopic";
import { HELP_TOPICS } from "../lib/topics";
import type { HelpTopicId } from "../types/help.types";

export interface HelpProblemsProps {
  topic: HelpTopicId;
}

interface ProblemDisclosureProps {
  question: string;
  answer: string;
  motionAllowed: boolean;
}

function ProblemDisclosure({ question, answer, motionAllowed }: ProblemDisclosureProps) {
  const [open, setOpen] = useState(false);
  const buttonId = useId();
  const panelId = useId();

  return (
    <li className="rounded-[var(--r-sm)] border border-border-default bg-bg-secondary">
      <button
        id={buttonId}
        type="button"
        aria-expanded={open}
        aria-controls={panelId}
        onClick={() => setOpen((value) => !value)}
        className={cn(
          "flex w-full cursor-pointer items-center gap-2 rounded-[var(--r-sm)] px-3 py-2 text-left small font-medium text-text-primary hover:bg-bg-glass",
          "[@media(max-width:760px)]:min-h-[44px]",
        )}
      >
        <ChevronRight
          size={15}
          aria-hidden="true"
          className={cn(
            "shrink-0 text-text-muted",
            motionAllowed && "transition-transform duration-[var(--t-1)] ease-[var(--ease)]",
            open && "rotate-90",
          )}
        />
        <span className="min-w-0 flex-1">{question}</span>
      </button>
      {open && (
        <div
          id={panelId}
          role="region"
          aria-labelledby={buttonId}
          className="border-t border-border-default px-3 py-2.5 small leading-relaxed text-text-secondary"
        >
          {answer}
        </div>
      )}
    </li>
  );
}

/**
 * Troubleshooting disclosures for a help topic. Each question toggles its own answer panel.
 */
export function HelpProblems({ topic }: HelpProblemsProps) {
  const t = useTranslations("help.ui");
  const motionAllowed = useMotionAllowed();
  const headingId = useId();
  const topicMeta = HELP_TOPICS[topic];
  const topicText = useHelpTopic(topic);

  if (!topicMeta || topicMeta.problems.length === 0) return null;

  return (
    <section aria-labelledby={headingId} className="stack gap-2">
      <h3 id={headingId} className="h3 text-text-primary">
        {t("problemsHeading")}
      </h3>
      <ul className="m-0 flex list-none flex-col gap-1.5 p-0">
        {topicMeta.problems.map((problemId) => {
          const problem = topicText.problems[problemId];
          if (!problem) return null;
          return (
            <ProblemDisclosure
              key={`${topic}:${problemId}`}
              question={problem.question}
              answer={problem.answer}
              motionAllowed={motionAllowed}
            />
          );
        })}
      </ul>
    </section>
  );
}
