import type { ReactNode } from "react";
import { cn } from "@/shared/lib/utils";
import styles from "./IncidentStory.module.css";

interface StoryStepProps {
  title: string;
  body: string;
  isActive: boolean;
  motionAllowed: boolean;
  stepRef: (node: HTMLLIElement | null) => void;
  inlineScene: ReactNode;
}

/**
 * Single narrative step in the incident timeline.
 * Shows its scene inline below 1024px; on desktop, highlights when centred next to the sticky stage.
 */
export function StoryStep({
  title,
  body,
  isActive,
  motionAllowed,
  stepRef,
  inlineScene,
}: StoryStepProps) {
  return (
    <li
      ref={stepRef}
      data-active={isActive ? "true" : "false"}
      className={cn(styles.stepBlock, "min-w-0")}
    >
      <div
        className={cn(styles.stepCopy, "flex flex-col gap-3", !isActive && styles.stepCopyInactive)}
      >
        <span
          aria-hidden="true"
          className={cn(
            styles.stepIndicator,
            motionAllowed && styles.stepIndicatorAnimated,
            isActive && styles.stepIndicatorActive,
          )}
        />
        <h3 className={cn(styles.stepTitle, "m-0 text-[var(--fg)]")}>{title}</h3>
        <p className="m-0 max-w-[60ch] text-[16px] leading-[1.6] text-[var(--fg-2)] sm:text-[17px] lg:text-[18px]">
          {body}
        </p>
      </div>

      <div className="mt-6 min-w-0 lg:hidden" aria-hidden="true">
        {inlineScene}
      </div>
    </li>
  );
}
