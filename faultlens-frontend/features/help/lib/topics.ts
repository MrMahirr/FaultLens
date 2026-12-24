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
    related: ["alarm-triage", "notify-slack", "notify-email"],
    requires: "edit",
  },
  "source-choose": {
    media: "image",
    steps: ["what", "pull", "push"],
    problems: ["type-missing"],
    related: ["source-http", "source-ssh", "source-host"],
    requires: "edit",
  },
  "source-http": {
    media: "video",
    steps: ["type", "name", "test", "key", "send", "verify"],
    problems: ["key-lost", "no-key-button"],
    related: ["source-choose", "api-key", "alarm-rule"],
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
  "alarm-triage": {
    media: "video",
    steps: ["read", "ack", "fix", "resolve"],
    problems: ["delete-or-resolve"],
    related: ["alarm-rule", "group-triage"],
    requires: "edit",
  },
  "api-key": {
    media: "video",
    steps: ["open", "name", "scope", "expiry", "copy"],
    problems: ["no-source", "leaked"],
    related: ["source-http", "deployment-add"],
    requires: "manageApiKeys",
  },
  "logs-search": {
    media: "video",
    steps: ["text", "narrow", "detail", "live"],
    problems: ["no-results"],
    related: ["group-triage", "source-choose"],
  },
  "group-triage": {
    media: "video",
    steps: ["what", "assign", "resolve", "ignore"],
    problems: ["wrong-click"],
    related: ["group-merge", "alarm-rule"],
    requires: "edit",
  },
  "group-merge": {
    media: "video",
    steps: ["when", "pick", "confirm", "undo"],
    problems: ["no-undo"],
    related: ["group-triage"],
    requires: "edit",
  },
  "deployment-add": {
    media: "video",
    steps: ["why", "form", "save", "ci"],
    problems: ["ci-401"],
    related: ["api-key", "group-triage"],
    requires: "edit",
  },
  "notify-slack": {
    media: "video",
    steps: ["slack", "toggle", "url", "save", "test"],
    problems: ["no-message"],
    related: ["alarm-rule", "notify-webhook", "notify-email"],
  },
  "notify-webhook": {
    media: "video",
    steps: ["endpoint", "toggle", "url", "save", "test"],
    problems: ["address-refused"],
    related: ["alarm-rule", "notify-slack", "notify-email"],
  },
  "notify-email": {
    media: "image",
    steps: ["address", "verify", "toggle", "test"],
    problems: ["no-smtp"],
    related: ["alarm-rule", "notify-slack"],
  },
  "member-invite": {
    media: "video",
    steps: ["open", "email", "role", "send"],
    problems: ["other-address"],
    related: ["member-roles", "staff-create"],
    // No `requires`: these screens are outside a project, where `useCan` reads the wrong role.
  },
  "staff-create": {
    media: "video",
    steps: ["open", "username", "access", "password"],
    problems: ["password-lost"],
    related: ["member-roles", "member-invite"],
    // No `requires`: these screens are outside a project, where `useCan` reads the wrong role.
  },
  "member-roles": {
    media: "image",
    steps: ["workspace", "project", "least"],
    problems: ["project-hidden"],
    related: ["member-invite", "staff-create"],
    // No `requires`: these screens are outside a project, where `useCan` reads the wrong role.
  },
  "project-create": {
    media: "video",
    steps: ["why", "open", "name", "save"],
    problems: ["last-project"],
    related: ["source-choose", "member-roles"],
    // No `requires`: these screens are outside a project, where `useCan` reads the wrong role.
  },
  dashboard: {
    media: "image",
    steps: ["stats", "severity", "feed", "health"],
    problems: ["all-empty"],
    related: ["source-choose", "logs-search"],
  },
  analyses: {
    media: "image",
    steps: ["what", "confidence", "suggestion", "again"],
    problems: ["list-empty"],
    related: ["group-triage", "logs-search"],
  },
};
