import { http, HttpResponse } from "msw";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { CreateRuleModal } from "@/features/alarms/components/CreateRuleModal";
import { MESSAGES } from "@/messages";
import { Modal } from "@/shared/components/ui/Modal";
import { API, ok, server } from "@/test/msw/server";
import { act, fireEvent, render, screen, within } from "@/test/rtl";
import { renderWithQuery } from "@/test/utils";
import { HelpButton } from "./HelpButton";

const ALARM_RULE = MESSAGES.tr.help.topics["alarm-rule"];
const CLICK_FOR_STEPS = MESSAGES.tr.help.ui.clickForSteps;

describe("HelpButton", () => {
  beforeEach(() => {
    vi.useFakeTimers();
  });

  afterEach(() => {
    vi.useRealTimers();
    delete document.documentElement.dataset.motion;
  });

  it("exposes accessible label, hidden description, dialog attributes, and button attrs", () => {
    render(<HelpButton topic="alarm-rule" />);

    const button = screen.getByRole("button", { name: "Yardım: Alarm kuralı oluşturma" });
    expect(button).toHaveAttribute("type", "button");
    expect(button).toHaveAttribute("aria-haspopup", "dialog");
    expect(button).toHaveAttribute("aria-expanded", "false");
    expect(button).toHaveAttribute("data-autofocus-skip");

    const descriptionId = button.getAttribute("aria-describedby");
    expect(descriptionId).toBeTruthy();
    const description = document.getElementById(descriptionId!);
    expect(description).toHaveClass("sr-only");
    expect(description).toHaveAttribute("aria-hidden", "true");
    expect(description).toHaveTextContent(ALARM_RULE.summary);
    expect(button).toHaveAccessibleDescription(ALARM_RULE.summary);
  });

  it("does not submit an enclosing form when clicked", () => {
    const onSubmit = vi.fn();
    render(
      <form
        onSubmit={(event) => {
          event.preventDefault();
          onSubmit();
        }}
      >
        <HelpButton topic="alarm-rule" />
      </form>,
    );

    const button = screen.getByRole("button", { name: "Yardım: Alarm kuralı oluşturma" });
    fireEvent.click(button);

    expect(onSubmit).not.toHaveBeenCalled();
    expect(button).toHaveAttribute("aria-expanded", "true");
  });

  it("shows the hint in document.body after 250 ms without changing aria-describedby", () => {
    const { container } = render(<HelpButton topic="alarm-rule" />);
    const button = screen.getByRole("button", { name: "Yardım: Alarm kuralı oluşturma" });
    const descriptionId = button.getAttribute("aria-describedby");
    expect(descriptionId).toBeTruthy();

    fireEvent.pointerEnter(button, { pointerType: "mouse" });
    act(() => {
      vi.advanceTimersByTime(249);
    });
    expect(screen.queryByRole("tooltip")).not.toBeInTheDocument();
    expect(button).toHaveAttribute("aria-describedby", descriptionId);

    act(() => {
      vi.advanceTimersByTime(1);
    });
    const hint = screen.getByRole("tooltip");
    expect(hint).toHaveTextContent(ALARM_RULE.summary);
    expect(hint).toHaveTextContent(CLICK_FOR_STEPS);
    // Visible tooltip is not the described-by target; the always-mounted sr-only span stays linked.
    expect(button).toHaveAttribute("aria-describedby", descriptionId);
    expect(hint.id).not.toBe(descriptionId);
    // Portaled to document.body, outside the component's mount container.
    expect(hint.parentElement).toBe(document.body);
    expect(container).not.toContainElement(hint);
  });

  it("cancels opening if the pointer leaves before 250 ms", () => {
    render(<HelpButton topic="alarm-rule" />);
    const button = screen.getByRole("button", { name: "Yardım: Alarm kuralı oluşturma" });

    fireEvent.pointerEnter(button, { pointerType: "mouse" });
    act(() => {
      vi.advanceTimersByTime(150);
    });
    fireEvent.pointerLeave(button, { pointerType: "mouse" });
    act(() => {
      vi.advanceTimersByTime(300);
    });

    expect(screen.queryByRole("tooltip")).not.toBeInTheDocument();
  });

  it("stays open when the pointer moves onto the hint and closes on leave", () => {
    render(<HelpButton topic="alarm-rule" />);
    const button = screen.getByRole("button", { name: "Yardım: Alarm kuralı oluşturma" });

    fireEvent.pointerEnter(button, { pointerType: "mouse" });
    act(() => {
      vi.advanceTimersByTime(250);
    });
    const hint = screen.getByRole("tooltip");

    fireEvent.pointerLeave(button, { pointerType: "mouse" });
    act(() => {
      vi.advanceTimersByTime(80);
    });
    fireEvent.pointerEnter(hint, { pointerType: "mouse" });
    act(() => {
      vi.advanceTimersByTime(500);
    });
    expect(screen.getByRole("tooltip")).toBeInTheDocument();

    fireEvent.pointerLeave(hint, { pointerType: "mouse" });
    act(() => {
      vi.advanceTimersByTime(200);
    });
    expect(screen.queryByRole("tooltip")).not.toBeInTheDocument();
    expect(button).toHaveAccessibleDescription(ALARM_RULE.summary);
  });

  it("closes the hint on Escape", () => {
    render(<HelpButton topic="alarm-rule" />);
    const button = screen.getByRole("button", { name: "Yardım: Alarm kuralı oluşturma" });

    fireEvent.pointerEnter(button, { pointerType: "mouse" });
    act(() => {
      vi.advanceTimersByTime(250);
    });
    expect(screen.getByRole("tooltip")).toBeInTheDocument();

    fireEvent.keyDown(document, { key: "Escape" });
    expect(screen.queryByRole("tooltip")).not.toBeInTheDocument();
    expect(button).toHaveAccessibleDescription(ALARM_RULE.summary);
  });

  it("closes only the hint on Escape inside a Modal even when focus is elsewhere", () => {
    const onClose = vi.fn();
    render(
      <Modal
        isOpen
        onClose={onClose}
        title="Alarm kuralı ekle"
        help={<HelpButton topic="alarm-rule" />}
      >
        <input aria-label="Kural adı" />
      </Modal>,
    );

    const dialog = screen.getByRole("dialog", { name: "Alarm kuralı ekle" });
    const helpButton = within(dialog).getByRole("button", {
      name: "Yardım: Alarm kuralı oluşturma",
    });
    const input = within(dialog).getByLabelText("Kural adı");

    // HelpButton has data-autofocus-skip, so initial focus lands on Close rather than HelpButton.
    expect(helpButton).not.toHaveFocus();

    // Move focus to the input, then hover the HelpButton with the mouse.
    input.focus();
    expect(input).toHaveFocus();
    fireEvent.pointerEnter(helpButton, { pointerType: "mouse" });
    act(() => {
      vi.advanceTimersByTime(250);
    });
    expect(screen.getByRole("tooltip")).toBeInTheDocument();

    // First Escape closes only the hint and leaves the Modal open.
    fireEvent.keyDown(input, { key: "Escape" });
    expect(screen.queryByRole("tooltip")).not.toBeInTheDocument();
    expect(onClose).not.toHaveBeenCalled();
    expect(screen.getByRole("dialog", { name: "Alarm kuralı ekle" })).toBeInTheDocument();

    // Second Escape now reaches Modal and closes it.
    fireEvent.keyDown(input, { key: "Escape" });
    expect(onClose).toHaveBeenCalledOnce();
  });

  it("does not open the hint for touch pointers and toggles aria-expanded on click", () => {
    render(<HelpButton topic="alarm-rule" />);
    const button = screen.getByRole("button", { name: "Yardım: Alarm kuralı oluşturma" });

    fireEvent.pointerEnter(button, { pointerType: "touch" });
    fireEvent.mouseEnter(button);
    act(() => {
      vi.advanceTimersByTime(500);
    });
    expect(screen.queryByRole("tooltip")).not.toBeInTheDocument();

    fireEvent.click(button);
    expect(button).toHaveAttribute("aria-expanded", "true");

    fireEvent.click(button);
    expect(button).toHaveAttribute("aria-expanded", "false");
  });

  it("hides an open hint when clicked and opens the help panel", () => {
    render(<HelpButton topic="alarm-rule" />);
    const button = screen.getByRole("button", { name: "Yardım: Alarm kuralı oluşturma" });

    fireEvent.pointerEnter(button, { pointerType: "mouse" });
    act(() => {
      vi.advanceTimersByTime(250);
    });
    expect(screen.getByRole("tooltip")).toBeInTheDocument();

    fireEvent.click(button);
    expect(screen.queryByRole("tooltip")).not.toBeInTheDocument();
    expect(button).toHaveAttribute("aria-expanded", "true");
    expect(screen.getByRole("dialog", { name: ALARM_RULE.title })).toBeInTheDocument();
  });

  it("opens the help panel when clicking the hint and prevents mousedown blur", () => {
    render(<HelpButton topic="alarm-rule" />);
    const button = screen.getByRole("button", { name: "Yardım: Alarm kuralı oluşturma" });

    fireEvent.pointerEnter(button, { pointerType: "mouse" });
    act(() => {
      vi.advanceTimersByTime(250);
    });
    const hint = screen.getByRole("tooltip");

    // preventDefault on mousedown stops the trigger button from blurring before click fires.
    expect(fireEvent.mouseDown(hint)).toBe(false);
    fireEvent.click(hint);

    expect(screen.queryByRole("tooltip")).not.toBeInTheDocument();
    expect(button).toHaveAttribute("aria-expanded", "true");
    expect(screen.getByRole("dialog", { name: ALARM_RULE.title })).toBeInTheDocument();
  });

  it("shows the hint on keyboard focus only when :focus-visible matches", () => {
    render(<HelpButton topic="alarm-rule" />);
    const button = screen.getByRole("button", { name: "Yardım: Alarm kuralı oluşturma" });

    const matchesSpy = vi.spyOn(button, "matches");
    matchesSpy.mockReturnValueOnce(false);
    fireEvent.focus(button);
    act(() => {
      vi.advanceTimersByTime(300);
    });
    expect(screen.queryByRole("tooltip")).not.toBeInTheDocument();

    matchesSpy.mockImplementationOnce(() => {
      throw new Error("unsupported selector");
    });
    fireEvent.focus(button);
    act(() => {
      vi.advanceTimersByTime(300);
    });
    expect(screen.queryByRole("tooltip")).not.toBeInTheDocument();

    matchesSpy.mockReturnValueOnce(true);
    fireEvent.focus(button);
    act(() => {
      vi.advanceTimersByTime(250);
    });
    expect(screen.getByRole("tooltip")).toBeInTheDocument();

    fireEvent.blur(button);
    expect(screen.queryByRole("tooltip")).not.toBeInTheDocument();
  });

  it("keeps the hint open on pointer leave while the button still matches :focus-visible", () => {
    render(<HelpButton topic="alarm-rule" />);
    const button = screen.getByRole("button", { name: "Yardım: Alarm kuralı oluşturma" });

    vi.spyOn(button, "matches").mockReturnValue(true);
    fireEvent.focus(button);
    act(() => {
      vi.advanceTimersByTime(250);
    });
    const hint = screen.getByRole("tooltip");

    // Passing the pointer over and off the button must not close a keyboard-focused hint.
    fireEvent.pointerEnter(button, { pointerType: "mouse" });
    fireEvent.pointerLeave(button, { pointerType: "mouse" });
    act(() => {
      vi.advanceTimersByTime(300);
    });
    expect(screen.getByRole("tooltip")).toBeInTheDocument();

    // Leaving the hint itself must also keep it open while :focus-visible still holds.
    fireEvent.pointerEnter(hint, { pointerType: "mouse" });
    fireEvent.pointerLeave(hint, { pointerType: "mouse" });
    act(() => {
      vi.advanceTimersByTime(300);
    });
    expect(screen.getByRole("tooltip")).toBeInTheDocument();

    fireEvent.blur(button);
    expect(screen.queryByRole("tooltip")).not.toBeInTheDocument();
  });

  it("closes the hint on ancestor/window scroll and resize, ignoring unrelated scrollers", () => {
    render(
      <div>
        <div data-testid="unrelated-scroller" />
        <div data-testid="scroller">
          <HelpButton topic="alarm-rule" />
        </div>
      </div>,
    );
    const button = screen.getByRole("button", { name: "Yardım: Alarm kuralı oluşturma" });

    fireEvent.pointerEnter(button, { pointerType: "mouse" });
    act(() => {
      vi.advanceTimersByTime(250);
    });
    expect(screen.getByRole("tooltip")).toBeInTheDocument();

    // An unrelated scrolling list must not dismiss the hint.
    fireEvent.scroll(screen.getByTestId("unrelated-scroller"));
    expect(screen.getByRole("tooltip")).toBeInTheDocument();

    // Scroll on an ancestor container fires only in capture phase and closes the hint.
    fireEvent.scroll(screen.getByTestId("scroller"));
    expect(screen.queryByRole("tooltip")).not.toBeInTheDocument();

    fireEvent.pointerEnter(button, { pointerType: "mouse" });
    act(() => {
      vi.advanceTimersByTime(250);
    });
    expect(screen.getByRole("tooltip")).toBeInTheDocument();

    fireEvent.scroll(document);
    expect(screen.queryByRole("tooltip")).not.toBeInTheDocument();

    fireEvent.pointerEnter(button, { pointerType: "mouse" });
    act(() => {
      vi.advanceTimersByTime(250);
    });
    expect(screen.getByRole("tooltip")).toBeInTheDocument();

    fireEvent.resize(window);
    expect(screen.queryByRole("tooltip")).not.toBeInTheDocument();
  });

  it("does not reopen the hint when the closing panel gives focus back", () => {
    server.use(http.get(`${API}/sources`, () => HttpResponse.json(ok([]))));
    const onModalClose = vi.fn();
    renderWithQuery(<CreateRuleModal isOpen onClose={onModalClose} />);

    const button = screen.getByRole("button", { name: "Yardım: Alarm kuralı oluşturma" });
    const matches = button.matches.bind(button);
    vi.spyOn(button, "matches").mockImplementation(
      (selector) => selector === ":focus-visible" || matches(selector),
    );

    fireEvent.click(button);
    const panel = screen.getByRole("dialog", { name: ALARM_RULE.title });
    fireEvent.keyDown(document.activeElement!, { key: "Escape" });
    expect(panel).not.toBeInTheDocument();
    expect(button).toHaveFocus();

    act(() => {
      vi.advanceTimersByTime(300);
    });
    expect(screen.queryByRole("tooltip")).not.toBeInTheDocument();

    fireEvent.keyDown(button, { key: "Escape" });
    expect(onModalClose).toHaveBeenCalledOnce();

    // Only that one focus is ignored: the next real one shows the hint again.
    act(() => {
      button.blur();
      button.focus();
    });
    act(() => {
      vi.advanceTimersByTime(250);
    });
    expect(screen.getByRole("tooltip")).toBeInTheDocument();
  });

  it("shows the hint on the next focus when the panel closed without moving focus", () => {
    render(<HelpButton topic="alarm-rule" />);
    const button = screen.getByRole("button", { name: "Yardım: Alarm kuralı oluşturma" });
    const matches = button.matches.bind(button);
    vi.spyOn(button, "matches").mockImplementation(
      (selector) => selector === ":focus-visible" || matches(selector),
    );

    fireEvent.click(button);
    const panel = screen.getByRole("dialog", { name: ALARM_RULE.title });
    // Safari does not focus a clicked button, so focus can be outside when the panel closes.
    act(() => {
      (document.activeElement as HTMLElement).blur();
    });
    fireEvent.click(within(panel).getByRole("button", { name: MESSAGES.tr.help.ui.close }));
    expect(button).not.toHaveFocus();

    act(() => {
      button.focus();
    });
    act(() => {
      vi.advanceTimersByTime(250);
    });
    expect(screen.getByRole("tooltip")).toBeInTheDocument();
  });

  it("clears pending timers on unmount and toggles pop animation with motion setting", () => {
    const { unmount } = render(<HelpButton topic="alarm-rule" />);
    const button = screen.getByRole("button", { name: "Yardım: Alarm kuralı oluşturma" });

    fireEvent.pointerEnter(button, { pointerType: "mouse" });
    act(() => {
      vi.advanceTimersByTime(250);
    });
    expect(screen.getByRole("tooltip")).toHaveStyle({
      animation: "pop var(--t-1) var(--ease) both",
    });

    fireEvent.pointerLeave(button, { pointerType: "mouse" });
    unmount();
    expect(vi.getTimerCount()).toBe(0);

    document.documentElement.dataset.motion = "off";
    render(<HelpButton topic="alarm-rule" />);
    const buttonOff = screen.getByRole("button", { name: "Yardım: Alarm kuralı oluşturma" });

    fireEvent.pointerEnter(buttonOff, { pointerType: "mouse" });
    act(() => {
      vi.advanceTimersByTime(250);
    });
    expect(screen.getByRole("tooltip")).toHaveStyle({ animation: "none" });
  });
});
