import type { Permission } from "@/features/auth/hooks/useCan";

/** Identifier of a contextual help topic; grows as new topics are added. */
export type HelpTopicId = "alarm-rule";

/** Structural metadata for a help topic; localized copy lives in `messages/<locale>/help.json`. */
export interface HelpTopic {
  media: "video" | "image";
  /** Ordered step ids matching `help.topics.<id>.steps`. */
  steps: readonly string[];
  /** Ordered troubleshooting ids matching `help.topics.<id>.problems`. */
  problems: readonly string[];
  /** Related topic ids shown at the bottom of the help panel. */
  related: readonly HelpTopicId[];
  /** Permission needed to run the task; others still read the guide with a role notice. */
  requires?: Permission;
}

export interface HelpStepText {
  title: string;
  body: string;
}

export interface HelpProblemText {
  question: string;
  answer: string;
}

/** Localized copy for one help topic, keyed by the step and problem ids from `HelpTopic`. */
export interface HelpTopicText {
  title: string;
  summary: string;
  steps: Record<string, HelpStepText>;
  problems: Record<string, HelpProblemText>;
}
