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
  "source-choose": {
    media: "image",
    steps: ["what", "push", "pull"],
    problems: ["type-missing"],
    related: ["source-http", "source-ssh", "source-host"],
    requires: "edit",
  },
  "source-http": {
    media: "video",
    steps: ["type", "name", "test", "key", "send", "verify"],
    problems: ["key-lost", "no-key-button"],
    related: ["source-choose", "alarm-rule"],
    requires: "edit",
  },
  "source-ssh": {
    media: "video",
    steps: ["type", "host", "auth", "read", "fingerprint", "save"],
    problems: ["address-refused", "fingerprint-mismatch"],
    related: ["source-choose", "alarm-rule"],
    requires: "edit",
  },
  "source-host": {
    media: "video",
    steps: ["type", "fill", "test", "save"],
    problems: ["type-missing"],
    related: ["source-choose", "source-ssh"],
    requires: "edit",
  },
};
