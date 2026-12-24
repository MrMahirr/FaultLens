import { afterEach, describe, expect, it } from "vitest";
import userEvent from "@testing-library/user-event";
import { MESSAGES } from "@/messages";
import { render, screen } from "@/test/rtl";
import { HelpProblems } from "./HelpProblems";

const NO_ALARM = MESSAGES.tr.help.topics["alarm-rule"].problems["no-alarm"];

describe("HelpProblems", () => {
  afterEach(() => {
    delete document.documentElement.dataset.motion;
  });

  it("renders collapsed disclosures and toggles the answer panel on click", async () => {
    const user = userEvent.setup();
    render(<HelpProblems topic="alarm-rule" />);

    expect(
      screen.getByRole("heading", { level: 3, name: MESSAGES.tr.help.ui.problemsHeading }),
    ).toBeInTheDocument();

    const trigger = screen.getByRole("button", { name: NO_ALARM.question });
    expect(trigger).toHaveAttribute("type", "button");
    expect(trigger).toHaveAttribute("aria-expanded", "false");
    expect(screen.queryByText(NO_ALARM.answer)).not.toBeInTheDocument();

    await user.click(trigger);
    expect(trigger).toHaveAttribute("aria-expanded", "true");
    const panelId = trigger.getAttribute("aria-controls");
    expect(panelId).toBeTruthy();
    const region = screen.getByRole("region", { name: NO_ALARM.question });
    expect(region.id).toBe(panelId);
    expect(region).toHaveTextContent(NO_ALARM.answer);

    await user.click(trigger);
    expect(trigger).toHaveAttribute("aria-expanded", "false");
    expect(screen.queryByText(NO_ALARM.answer)).not.toBeInTheDocument();
  });

  it("transitions the chevron when motion is on", () => {
    render(<HelpProblems topic="alarm-rule" />);

    const trigger = screen.getByRole("button", { name: NO_ALARM.question });
    expect(trigger.querySelector("svg")).toHaveClass("transition-transform");
  });

  it("omits chevron transition classes when motion is disabled", () => {
    document.documentElement.dataset.motion = "off";
    render(<HelpProblems topic="alarm-rule" />);

    const trigger = screen.getByRole("button", { name: NO_ALARM.question });
    const icon = trigger.querySelector("svg");
    expect(icon?.getAttribute("class") ?? "").not.toContain("transition-transform");
  });
});
