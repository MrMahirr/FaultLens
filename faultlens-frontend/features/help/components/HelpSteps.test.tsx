import { describe, expect, it, vi } from "vitest";
import { MESSAGES } from "@/messages";
import { fireEvent, render, screen, within } from "@/test/rtl";
import { HELP_TOPICS } from "../lib/topics";
import type { HelpTopicText } from "../types/help.types";
import { HelpSteps } from "./HelpSteps";

const ALARM_RULE: HelpTopicText = MESSAGES.tr.help.topics["alarm-rule"];
const ALARM_RULE_STEP_IDS = HELP_TOPICS["alarm-rule"].steps;

describe("HelpSteps", () => {
  it("renders an ordered list of numbered plain-text steps when onSelect is omitted", () => {
    render(<HelpSteps topic="alarm-rule" activeStep="condition" />);

    expect(
      screen.getByRole("heading", { level: 3, name: MESSAGES.tr.help.ui.stepsHeading }),
    ).toBeInTheDocument();

    const list = screen.getByRole("list");
    expect(list.tagName).toBe("OL");

    const items = within(list).getAllByRole("listitem");
    expect(items).toHaveLength(ALARM_RULE_STEP_IDS.length);
    expect(within(list).queryAllByRole("button")).toHaveLength(0);

    ALARM_RULE_STEP_IDS.forEach((stepId, index) => {
      const step = ALARM_RULE.steps[stepId];
      expect(items[index]).toHaveTextContent(String(index + 1));
      expect(items[index]).toHaveTextContent(step.title);
      expect(items[index]).toHaveTextContent(step.body);
    });

    const activeIndex = ALARM_RULE_STEP_IDS.indexOf("condition");
    expect(items[activeIndex]).toHaveAttribute("aria-current", "step");
    expect(items[activeIndex].className).toContain("border-l-[3px]");
    expect(items[activeIndex].style.borderLeftColor).toBe("var(--signal-ink)");

    expect(items[0]).not.toHaveAttribute("aria-current");
    expect(items[0].style.borderLeftColor).toBe("transparent");
  });

  it("renders step buttons named with playFromStep and invokes onSelect", () => {
    const onSelect = vi.fn();
    render(<HelpSteps topic="alarm-rule" activeStep="type" onSelect={onSelect} />);

    const buttons = screen.getAllByRole("button");
    expect(buttons).toHaveLength(ALARM_RULE_STEP_IDS.length);

    const typeTitle = ALARM_RULE.steps.type.title;
    const typeButton = screen.getByRole("button", {
      name: `Bu adımdan oynat: ${typeTitle}`,
    });
    expect(typeButton).toHaveAttribute("type", "button");
    expect(typeButton).toHaveAttribute("aria-current", "step");
    expect(typeButton.className).toContain("border-l-[3px]");
    expect(typeButton.style.borderLeftColor).toBe("var(--signal-ink)");

    const saveTitle = ALARM_RULE.steps.save.title;
    const saveButton = screen.getByRole("button", {
      name: `Bu adımdan oynat: ${saveTitle}`,
    });
    expect(saveButton).not.toHaveAttribute("aria-current");
    expect(saveButton.style.borderLeftColor).toBe("transparent");

    fireEvent.click(saveButton);
    expect(onSelect).toHaveBeenCalledOnce();
    expect(onSelect).toHaveBeenCalledWith("save");
  });

  it("shows m:ss chapter times and keeps steps without a chapter as plain text", () => {
    const onSelect = vi.fn();
    render(
      <HelpSteps
        topic="alarm-rule"
        activeStep="type"
        onSelect={onSelect}
        chapters={[
          { step: "open", startMs: 0 },
          { step: "type", startMs: 7_000 },
          { step: "condition", startMs: 15_000 },
        ]}
      />,
    );

    const buttons = screen.getAllByRole("button");
    expect(buttons).toHaveLength(3);
    expect(buttons[0]).toHaveTextContent("0:00");
    expect(buttons[1]).toHaveTextContent("0:07");
    expect(buttons[2]).toHaveTextContent("0:15");

    // Steps absent from chapters remain plain text without a button.
    expect(
      screen.queryByRole("button", { name: `Bu adımdan oynat: ${ALARM_RULE.steps.save.title}` }),
    ).not.toBeInTheDocument();
    expect(screen.getByText(ALARM_RULE.steps.save.title)).toBeInTheDocument();
  });

  it("sizes the step number with the text-xs token", () => {
    render(<HelpSteps topic="alarm-rule" activeStep={null} />);

    const badge = within(screen.getAllByRole("listitem")[0]).getByText("1");
    expect(badge).toHaveClass("text-xs");
  });

  it("includes the chapter time in the step button's description", () => {
    render(
      <HelpSteps
        topic="alarm-rule"
        activeStep={null}
        onSelect={() => {}}
        chapters={[{ step: "type", startMs: 7_000 }]}
      />,
    );

    expect(screen.getByRole("button")).toHaveAccessibleDescription(
      `${ALARM_RULE.steps.type.body} 0:07`,
    );
  });
});
