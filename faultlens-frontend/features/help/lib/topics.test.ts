import { statSync } from "node:fs";
import { join } from "node:path";
import { NextIntlClientProvider } from "next-intl";
import { createElement, type ComponentProps, type ReactNode } from "react";
import { describe, expect, it } from "vitest";
import type { Permission } from "@/features/auth/hooks/useCan";
import { LOCALES } from "@/i18n/config";
import { MESSAGES } from "@/messages";
import { renderHook } from "@/test/rtl";
import { useHelpTopic } from "../hooks/useHelpTopic";
import type { HelpTopicId, HelpTopicText } from "../types/help.types";
import { HELP_TOPICS } from "./topics";

const MAX_SUMMARY_LENGTH = 140;
const MAX_HELP_FILE_BYTES = 30 * 1024;
const ALL_PERMISSIONS: readonly Permission[] = [
  "edit",
  "delete",
  "manageUsers",
  "manageSystem",
  "manageApiKeys",
];

function topicIds(): HelpTopicId[] {
  return Object.keys(HELP_TOPICS) as HelpTopicId[];
}

describe("HELP_TOPICS", () => {
  it("matches the topic keys in every language", () => {
    const expected = topicIds().sort();
    for (const locale of LOCALES) {
      expect(Object.keys(MESSAGES[locale].help.topics).sort(), locale).toEqual(expected);
    }
  });

  it("matches step and problem ids in every language without duplicates", () => {
    for (const id of topicIds()) {
      const topic = HELP_TOPICS[id];
      expect(new Set(topic.steps).size, `${id} duplicate steps`).toBe(topic.steps.length);
      expect(new Set(topic.problems).size, `${id} duplicate problems`).toBe(topic.problems.length);

      for (const locale of LOCALES) {
        const text: HelpTopicText = MESSAGES[locale].help.topics[id];
        expect(Object.keys(text.steps).sort(), `${locale}:${id} steps`).toEqual(
          [...topic.steps].sort(),
        );
        expect(Object.keys(text.problems).sort(), `${locale}:${id} problems`).toEqual(
          [...topic.problems].sort(),
        );
      }
    }
  });

  it("never lists a topic as related to itself and only references known topics", () => {
    const known = new Set<string>(topicIds());
    for (const id of topicIds()) {
      const { related } = HELP_TOPICS[id];
      expect(related, `${id} self-reference`).not.toContain(id);
      expect(new Set(related).size, `${id} duplicate related`).toBe(related.length);
      for (const target of related) {
        expect(known.has(target), `${id} -> ${target}`).toBe(true);
      }
    }
  });

  it("keeps every summary within 140 characters", () => {
    for (const locale of LOCALES) {
      for (const id of topicIds()) {
        const { summary } = MESSAGES[locale].help.topics[id];
        expect(summary.length, `${locale}:${id}`).toBeLessThanOrEqual(MAX_SUMMARY_LENGTH);
      }
    }
  });

  it("uses plain text without ICU placeholders in topic copy", () => {
    for (const locale of LOCALES) {
      for (const id of topicIds()) {
        const text: HelpTopicText = MESSAGES[locale].help.topics[id];
        expect(text.title, `${locale}:${id}.title`).not.toMatch(/[{}]/);
        expect(text.summary, `${locale}:${id}.summary`).not.toMatch(/[{}]/);
        for (const [stepId, step] of Object.entries(text.steps)) {
          expect(step.title, `${locale}:${id}.${stepId}.title`).not.toMatch(/[{}]/);
          expect(step.body, `${locale}:${id}.${stepId}.body`).not.toMatch(/[{}]/);
        }
        for (const [problemId, problem] of Object.entries(text.problems)) {
          expect(problem.question, `${locale}:${id}.${problemId}.question`).not.toMatch(/[{}]/);
          expect(problem.answer, `${locale}:${id}.${problemId}.answer`).not.toMatch(/[{}]/);
        }
      }
    }
  });

  it("keeps each help.json file within 30 KB", () => {
    for (const locale of LOCALES) {
      const size = statSync(join(process.cwd(), "messages", locale, "help.json")).size;
      expect(size, `${locale}/help.json`).toBeLessThanOrEqual(MAX_HELP_FILE_BYTES);
    }
  });

  it("provides a role notice for every permission in every language", () => {
    for (const locale of LOCALES) {
      for (const permission of ALL_PERMISSIONS) {
        const notice = MESSAGES[locale].help.ui.roleNotice[permission];
        expect(notice.trim(), `${locale}:${permission}`).not.toBe("");
      }
    }
  });
});

describe("useHelpTopic", () => {
  it("returns the active locale topic text", () => {
    const { result } = renderHook(() => useHelpTopic("alarm-rule"));
    expect(result.current).toEqual(MESSAGES.tr.help.topics["alarm-rule"]);
  });

  it("switches copy with the active NextIntlClientProvider locale", () => {
    function EnglishWrapper({ children }: { children: ReactNode }) {
      const props: ComponentProps<typeof NextIntlClientProvider> = {
        locale: "en",
        messages: MESSAGES.en,
        timeZone: "Europe/Istanbul",
        children,
      };
      return createElement(NextIntlClientProvider, props);
    }

    const { result } = renderHook(() => useHelpTopic("alarm-rule"), { wrapper: EnglishWrapper });
    expect(result.current).toEqual(MESSAGES.en.help.topics["alarm-rule"]);
  });
});
