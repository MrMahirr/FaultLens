import type { Permission } from "@/features/auth/hooks/useCan";
import type { Locale } from "@/i18n/config";
import type { ThemeId } from "@/shared/lib/theme";

/** Identifier of a contextual help topic; grows as new topics are added. */
export type HelpTopicId =
  | "alarm-rule"
  | "alarm-triage"
  | "source-choose"
  | "source-http"
  | "source-ssh"
  | "source-host"
  | "api-key"
  | "logs-search"
  | "group-triage"
  | "group-merge"
  | "deployment-add"
  | "notify-slack"
  | "notify-webhook"
  | "notify-email"
  | "member-invite"
  | "staff-create"
  | "member-roles"
  | "project-create"
  | "dashboard"
  | "analyses";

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

/** Start offset of one help step inside a walkthrough video. */
export interface HelpMediaChapter {
  step: string;
  startMs: number;
}

/** One generated media asset entry inside `media.manifest.json`. */
export interface HelpMediaEntry {
  kind: "video" | "image";
  /** Versioned public path, e.g. `/help/alarm-rule.tr.sahil.mp4?v=<sha256[:10]>`. */
  src: string;
  poster?: string;
  width: number;
  height: number;
  durationMs?: number;
  chapters?: HelpMediaChapter[];
  /** Images: the step ids of the numbered markers, in order. */
  steps?: string[];
}

/** Partial lookup table of generated media assets keyed by topic, locale, and theme. */
export type HelpMediaManifest = Partial<
  Record<HelpTopicId, Partial<Record<Locale, Partial<Record<ThemeId, HelpMediaEntry>>>>>
>;
