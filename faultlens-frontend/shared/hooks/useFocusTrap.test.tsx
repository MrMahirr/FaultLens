import userEvent from "@testing-library/user-event";
import { useEffect, useRef } from "react";
import { describe, expect, it } from "vitest";
import { registerCompanion } from "@/shared/lib/companion";
import { fireEvent, render, screen } from "@/test/rtl";
import { restoreFocusInside, useFocusTrap } from "./useFocusTrap";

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

describe("useFocusTrap with a companion panel", () => {
  function TrapWithCompanion({
    companionFirst = false,
    withCompanion = true,
  }: {
    companionFirst?: boolean;
    withCompanion?: boolean;
  }) {
    const dialogRef = useRef<HTMLDivElement>(null);
    const companionRef = useRef<HTMLDivElement>(null);
    useFocusTrap(dialogRef, true);

    useEffect(() => {
      if (!withCompanion || !companionRef.current) return;
      return registerCompanion(companionRef.current);
    }, [withCompanion]);

    const dialog = (
      <div ref={dialogRef} role="dialog" aria-modal="true" aria-label="Dialog" tabIndex={-1}>
        <button type="button">Dialog first</button>
        <button type="button">Dialog last</button>
      </div>
    );

    const companion = withCompanion ? (
      <div ref={companionRef} id="companion-panel" role="dialog" aria-label="Help" tabIndex={-1}>
        <h2 tabIndex={-1}>Help heading</h2>
        <button type="button">Help first</button>
        <button type="button">Help last</button>
      </div>
    ) : null;

    return (
      <>
        <button type="button">Page behind</button>
        {companionFirst ? (
          <>
            {companion}
            {dialog}
          </>
        ) : (
          <>
            {dialog}
            {companion}
          </>
        )}
      </>
    );
  }

  it.each([false, true])(
    "cycles Tab and Shift+Tab across dialog and companion (companionFirst=%s)",
    async (companionFirst) => {
      const user = userEvent.setup();
      render(<TrapWithCompanion companionFirst={companionFirst} />);

      expect(button("Dialog first")).toHaveFocus();

      await user.tab();
      expect(button("Dialog last")).toHaveFocus();
      await user.tab();
      expect(button("Help first")).toHaveFocus();
      await user.tab();
      expect(button("Help last")).toHaveFocus();
      await user.tab();
      expect(button("Dialog first")).toHaveFocus();

      await user.tab({ shift: true });
      expect(button("Help last")).toHaveFocus();
      await user.tab({ shift: true });
      expect(button("Help first")).toHaveFocus();
      await user.tab({ shift: true });
      expect(button("Dialog last")).toHaveFocus();
      await user.tab({ shift: true });
      expect(button("Dialog first")).toHaveFocus();

      // Non-tabbable heading inside companion moves into the companion or back into the dialog.
      screen.getByRole("heading", { name: "Help heading" }).focus();
      await user.tab();
      expect(button("Help first")).toHaveFocus();

      screen.getByRole("heading", { name: "Help heading" }).focus();
      await user.tab({ shift: true });
      expect(button("Dialog last")).toHaveFocus();
    },
  );

  it("wraps only within the dialog when no companion is registered", async () => {
    const user = userEvent.setup();
    render(<TrapWithCompanion withCompanion={false} />);

    expect(button("Dialog first")).toHaveFocus();
    await user.tab();
    expect(button("Dialog last")).toHaveFocus();
    await user.tab();
    expect(button("Dialog first")).toHaveFocus();
    await user.tab({ shift: true });
    expect(button("Dialog last")).toHaveFocus();
  });
});

describe("restoreFocusInside", () => {
  function DialogHarness({
    removeField = false,
    disableField = false,
    hideField = false,
    displayNone = false,
    inertField = false,
  }: {
    removeField?: boolean;
    disableField?: boolean;
    hideField?: boolean;
    displayNone?: boolean;
    inertField?: boolean;
  }) {
    const ref = useRef<HTMLDivElement>(null);
    useFocusTrap(ref, true);
    return (
      <>
        <div ref={ref} role="dialog" aria-modal="true" aria-label="Tracked" tabIndex={-1}>
          <button type="button" data-autofocus-skip="">
            Help
          </button>
          <button type="button">Close</button>
          {!removeField && (
            <div
              hidden={hideField}
              inert={inertField}
              style={displayNone ? { display: "none" } : undefined}
            >
              <input aria-label="Rule name" disabled={disableField} />
            </div>
          )}
        </div>
        <button type="button">Outside panel</button>
      </>
    );
  }

  it("keeps initial focus unchanged and restores the last focused element in the dialog", async () => {
    const user = userEvent.setup();
    render(<DialogHarness />);

    // Initial focus still skips data-autofocus-skip and lands on Close.
    expect(button("Close")).toHaveFocus();

    const input = screen.getByLabelText("Rule name");
    await user.click(input);
    expect(input).toHaveFocus();

    // Moving focus outside the modal preserves the last focused element inside it.
    await user.click(button("Outside panel"));
    expect(button("Outside panel")).toHaveFocus();

    restoreFocusInside(screen.getByRole("dialog", { name: "Tracked" }));
    expect(input).toHaveFocus();
  });

  it("restores a data-autofocus-skip trigger when that was last focused in the dialog", async () => {
    const user = userEvent.setup();
    render(<DialogHarness />);

    const helpBtn = button("Help");
    await user.click(helpBtn);
    await user.click(button("Outside panel"));

    restoreFocusInside(screen.getByRole("dialog", { name: "Tracked" }));
    expect(helpBtn).toHaveFocus();
  });

  it.each([
    ["removed", { removeField: true }],
    ["disabled", { disableField: true }],
    ["hidden via attribute", { hideField: true }],
    ["hidden via display:none", { displayNone: true }],
    ["inert", { inertField: true }],
  ])("falls back to focusInside when the last focused element is %s", async (_label, props) => {
    const user = userEvent.setup();
    const { rerender } = render(<DialogHarness />);

    await user.click(screen.getByLabelText("Rule name"));
    await user.click(button("Outside panel"));

    rerender(<DialogHarness {...props} />);

    restoreFocusInside(screen.getByRole("dialog", { name: "Tracked" }));
    expect(button("Close")).toHaveFocus();
  });

  it("does not overwrite the tracked field when the dialog container is focused", async () => {
    const user = userEvent.setup();
    render(<DialogHarness />);

    const dialog = screen.getByRole("dialog", { name: "Tracked" });
    const input = screen.getByLabelText("Rule name");

    await user.click(input);
    dialog.focus();
    await user.click(button("Outside panel"));

    restoreFocusInside(dialog);
    expect(input).toHaveFocus();
  });
});
