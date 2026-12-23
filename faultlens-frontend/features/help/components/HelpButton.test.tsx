import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { MESSAGES } from "@/messages";
import { Modal } from "@/shared/components/ui/Modal";
import { act, fireEvent, render, screen, within } from "@/test/rtl";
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

  it("exposes accessible label, dialog attributes, type='button', and data-autofocus-skip", () => {
    render(<HelpButton topic="alarm-rule" />);

    const button = screen.getByRole("button", { name: "Yardım: Alarm kuralı oluşturma" });
    expect(button).toHaveAttribute("type", "button");
    expect(button).toHaveAttribute("aria-haspopup", "dialog");
    expect(button).toHaveAttribute("aria-expanded", "false");
    expect(button).toHaveAttribute("data-autofocus-skip");
    expect(button).not.toHaveAttribute("aria-describedby");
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

  it("shows the summary hint in document.body after 250 ms and links aria-describedby", () => {
    const { container } = render(<HelpButton topic="alarm-rule" />);
    const button = screen.getByRole("button", { name: "Yardım: Alarm kuralı oluşturma" });

    fireEvent.pointerEnter(button, { pointerType: "mouse" });
    act(() => {
      vi.advanceTimersByTime(249);
    });
    expect(screen.queryByRole("tooltip")).not.toBeInTheDocument();
    expect(button).not.toHaveAttribute("aria-describedby");

    act(() => {
      vi.advanceTimersByTime(1);
    });
    const hint = screen.getByRole("tooltip");
    expect(hint).toHaveTextContent(ALARM_RULE.summary);
    expect(hint).toHaveTextContent(CLICK_FOR_STEPS);
    expect(button).toHaveAttribute("aria-describedby", hint.id);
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
    expect(button).not.toHaveAttribute("aria-describedby");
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
    expect(button).not.toHaveAttribute("aria-describedby");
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

  it("closes the hint on scroll and resize", () => {
    render(
      <div data-testid="scroller">
        <HelpButton topic="alarm-rule" />
      </div>,
    );
    const button = screen.getByRole("button", { name: "Yardım: Alarm kuralı oluşturma" });

    fireEvent.pointerEnter(button, { pointerType: "mouse" });
    act(() => {
      vi.advanceTimersByTime(250);
    });
    expect(screen.getByRole("tooltip")).toBeInTheDocument();

    // Scroll on a nested container fires only in capture phase.
    fireEvent.scroll(screen.getByTestId("scroller"));
    expect(screen.queryByRole("tooltip")).not.toBeInTheDocument();

    fireEvent.pointerEnter(button, { pointerType: "mouse" });
    act(() => {
      vi.advanceTimersByTime(250);
    });
    expect(screen.getByRole("tooltip")).toBeInTheDocument();

    fireEvent.resize(window);
    expect(screen.queryByRole("tooltip")).not.toBeInTheDocument();
  });

  it("clears pending timers on unmount and respects reduced motion", () => {
    document.documentElement.dataset.motion = "off";
    const { unmount } = render(<HelpButton topic="alarm-rule" />);
    const button = screen.getByRole("button", { name: "Yardım: Alarm kuralı oluşturma" });

    fireEvent.pointerEnter(button, { pointerType: "mouse" });
    act(() => {
      vi.advanceTimersByTime(250);
    });
    expect(screen.getByRole("tooltip")).toHaveStyle({ animation: "none" });

    fireEvent.pointerLeave(button, { pointerType: "mouse" });
    unmount();
    expect(vi.getTimerCount()).toBe(0);
  });
});
