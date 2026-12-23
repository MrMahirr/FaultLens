import type { HelpTopic, HelpTopicId } from "../types/help.types";

/**
 * Registry of all contextual help topics. The `steps` and `problems` arrays define display order;
 * `topics.test.ts` verifies that every id matches `messages/<locale>/help.json` in all locales.
 */
export const HELP_TOPICS: Record<HelpTopicId, HelpTopic> = {
  "alarm-rule": {
    media: "video",
    steps: ["open", "type", "condition", "channels", "cooldown", "save"],
    problems: ["no-alarm"],
    related: [],
    requires: "edit",
  },
};
