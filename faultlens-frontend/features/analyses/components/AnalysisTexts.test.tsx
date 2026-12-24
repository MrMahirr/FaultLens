import userEvent from "@testing-library/user-event";
import { beforeEach, describe, expect, it } from "vitest";
import { LogAnalyses } from "@/features/logs/components/LogAnalyses";
import type { LogEntryDto } from "@/features/logs/types/log.types";
import { AnalysisType, Severity } from "@/shared/types/common.types";
import { IntlWrapper, screen, within } from "@/test/rtl";
import { renderInProject, signInAs } from "@/test/utils";
import type { AnalysisResultDto } from "../types/analysis.types";
import { AnalysisCard } from "./AnalysisCard";

const analysis: AnalysisResultDto = {
  id: 1,
  rootCause: "JVM heap alanı doldu.",
  rootCauseEn: "The JVM heap is full.",
  suggestion: "Heap dump al.",
  suggestionEn: "Take a heap dump.",
  confidenceScore: 0.95,
  engineType: AnalysisType.RULE_BASED,
  analyzedAt: "2026-11-05T10:00:00Z",
};
/** As the AI engine or an earlier version wrote it: Turkish only. */
const turkishOnly = { ...analysis, rootCauseEn: null, suggestionEn: null };

const log: LogEntryDto = {
  id: 5,
  sourceId: 1,
  severity: Severity.ERROR,
  message: "boom",
  timestamp: "2026-11-05T10:00:00Z",
};

describe.each([
  ["en", analysis, "The JVM heap is full.", "Take a heap dump."],
  ["en", turkishOnly, "JVM heap alanı doldu.", "Heap dump al."],
  ["tr", analysis, "JVM heap alanı doldu.", "Heap dump al."],
] as const)("analysis texts in %s", (locale, data, rootCause, suggestion) => {
  beforeEach(() => signInAs("VIEWER"));

  it(`shows "${rootCause}" on the card and in its details`, async () => {
    renderInProject(
      <IntlWrapper locale={locale}>
        <ul>
          <AnalysisCard analysis={data} index={0} />
        </ul>
      </IntlWrapper>,
    );

    expect(await screen.findByText(rootCause)).toBeInTheDocument();
    await userEvent.click(screen.getByRole("button", { name: /^(Details|Ayrıntılar)$/ }));
    const dialog = await screen.findByRole("dialog");

    expect(within(dialog).getByText(rootCause)).toBeInTheDocument();
    expect(within(dialog).getByText(suggestion)).toBeInTheDocument();
  });

  it(`shows "${rootCause}" in the analyses of a log`, async () => {
    renderInProject(
      <IntlWrapper locale={locale}>
        <LogAnalyses log={log} analyses={[data]} loading={false} />
      </IntlWrapper>,
    );

    expect(await screen.findByText(rootCause)).toBeInTheDocument();
    expect(screen.getByText(suggestion)).toBeInTheDocument();
  });
});
