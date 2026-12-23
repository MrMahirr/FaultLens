import userEvent from "@testing-library/user-event";
import { useRef } from "react";
import { describe, expect, it } from "vitest";
import { fireEvent, render, screen } from "@/test/rtl";
import { useFocusTrap } from "./useFocusTrap";

function Trap() {
  const ref = useRef<HTMLDivElement>(null);
  useFocusTrap(ref, true);
  return (
    <>
      <button type="button">Outside before</button>
      <div ref={ref} role="dialog" aria-label="Trap" tabIndex={-1}>
        <button type="button">First</button>
        <h2 tabIndex={-1}>Heading</h2>
        <button type="button">Middle</button>
        <button type="button">Last</button>
        <p tabIndex={-1}>Trailing note</p>
      </div>
      <button type="button">Outside after</button>
    </>
  );
}

const button = (name: string) => screen.getByRole("button", { name });

describe("useFocusTrap with focus on an element that is not tabbable", () => {
  it.each([
    ["the container, which nothing precedes,", () => screen.getByRole("dialog"), "Last"],
    ["a heading", () => screen.getByRole("heading"), "First"],
    ["a trailing note", () => screen.getByText("Trailing note"), "Last"],
  ])("moves Shift+Tab from %s to the previous item or wraps", async (_label, target, expected) => {
    const user = userEvent.setup();
    render(<Trap />);

    target().focus();
    await user.tab({ shift: true });

    expect(button(expected)).toHaveFocus();
  });

  it("moves Tab to the next item in document order", async () => {
    const user = userEvent.setup();
    render(<Trap />);

    screen.getByRole("heading").focus();
    await user.tab();
    expect(button("Middle")).toHaveFocus();

    screen.getByRole("dialog").focus();
    await user.tab();
    expect(button("First")).toHaveFocus();
  });

  it("wraps Tab to the first item when nothing tabbable follows", async () => {
    const user = userEvent.setup();
    render(<Trap />);

    screen.getByText("Trailing note").focus();
    await user.tab();

    expect(button("First")).toHaveFocus();
  });
});

describe("useFocusTrap with a video", () => {
  function VideoTrap() {
    const ref = useRef<HTMLDivElement>(null);
    useFocusTrap(ref, true);
    return (
      <div ref={ref} role="dialog" aria-label="Trap" tabIndex={-1}>
        <button type="button">First</button>
        {/* jsdom focuses a video only with a tabindex; -1 keeps it off the attribute selector. */}
        <video controls aria-label="Demo" tabIndex={-1} />
        <button type="button">Last</button>
      </div>
    );
  }

  it("leaves Tab and Shift+Tab on a video with controls to the browser", () => {
    render(<VideoTrap />);

    // The browser walks the built-in controls itself, so the trap must not prevent either key.
    const video = screen.getByLabelText("Demo");
    video.focus();
    expect(video).toHaveFocus();

    expect(fireEvent.keyDown(video, { key: "Tab" })).toBe(true);
    expect(fireEvent.keyDown(video, { key: "Tab", shiftKey: true })).toBe(true);
  });
});
