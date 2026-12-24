import { useRef } from "react";
import { afterEach, describe, expect, it, vi } from "vitest";
import { fireEvent, render, screen } from "@/test/rtl";
import { HelpHint } from "./HelpHint";

function makeRect(left: number, top: number, width = 30, height = 30): DOMRect {
  return {
    left,
    top,
    width,
    height,
    right: left + width,
    bottom: top + height,
    x: left,
    y: top,
    toJSON: () => ({}),
  };
}

function HelpHintHarness({
  anchorRect,
  onClick = vi.fn(),
  onPointerEnter = vi.fn(),
  onPointerLeave = vi.fn(),
}: {
  anchorRect: DOMRect;
  onClick?: () => void;
  onPointerEnter?: () => void;
  onPointerLeave?: () => void;
}) {
  const anchorRef = useRef<HTMLButtonElement>(null);

  const setAnchor = (node: HTMLButtonElement | null) => {
    anchorRef.current = node;
    if (node) {
      node.getBoundingClientRect = () => anchorRect;
    }
  };

  return (
    <>
      <button ref={setAnchor} type="button">
        Trigger
      </button>
      <HelpHint
        anchorRef={anchorRef}
        summary="Özet metin."
        onClick={onClick}
        onPointerEnter={onPointerEnter}
        onPointerLeave={onPointerLeave}
      />
    </>
  );
}

describe("HelpHint", () => {
  afterEach(() => {
    vi.restoreAllMocks();
    delete document.documentElement.dataset.motion;
  });

  it("positions below the anchor using offset size and documentElement client size", () => {
    vi.spyOn(HTMLElement.prototype, "offsetWidth", "get").mockReturnValue(280);
    vi.spyOn(HTMLElement.prototype, "offsetHeight", "get").mockReturnValue(96);
    vi.spyOn(document.documentElement, "clientWidth", "get").mockReturnValue(1000);
    vi.spyOn(document.documentElement, "clientHeight", "get").mockReturnValue(700);

    render(<HelpHintHarness anchorRect={makeRect(300, 48)} />);

    const hint = screen.getByRole("tooltip");
    // top = bottom(78) + gap(8) = 86; left = 300 + 15 - 140 = 175.
    expect(hint.style.top).toBe("86px");
    expect(hint.style.left).toBe("175px");
    expect(hint.dataset.side).toBe("bottom");
  });

  it("flips above and clamps against documentElement clientWidth/clientHeight", () => {
    vi.spyOn(HTMLElement.prototype, "offsetWidth", "get").mockReturnValue(280);
    vi.spyOn(HTMLElement.prototype, "offsetHeight", "get").mockReturnValue(96);
    // Distinct from jsdom's 1024x768 window.innerWidth/innerHeight to prove client* is used.
    vi.spyOn(document.documentElement, "clientWidth", "get").mockReturnValue(1000);
    vi.spyOn(document.documentElement, "clientHeight", "get").mockReturnValue(700);

    render(<HelpHintHarness anchorRect={makeRect(960, 640)} />);

    const hint = screen.getByRole("tooltip");
    // Flips above: top = 640 - 8 - 96 = 536; right-clamped: left = 1000 - 280 - 8 = 712.
    expect(hint.style.top).toBe("536px");
    expect(hint.style.left).toBe("712px");
    expect(hint.dataset.side).toBe("top");
  });

  it("sets pop animation when motion is on and 'none' when motion is off", () => {
    const { unmount } = render(<HelpHintHarness anchorRect={makeRect(300, 48)} />);
    expect(screen.getByRole("tooltip")).toHaveStyle({
      animation: "pop var(--t-1) var(--ease) both",
    });
    unmount();

    document.documentElement.dataset.motion = "off";
    render(<HelpHintHarness anchorRect={makeRect(300, 48)} />);
    expect(screen.getByRole("tooltip")).toHaveStyle({ animation: "none" });
  });

  it("prevents mousedown default and calls onClick when clicked", () => {
    const onClick = vi.fn();
    render(<HelpHintHarness anchorRect={makeRect(300, 48)} onClick={onClick} />);

    const hint = screen.getByRole("tooltip");
    expect(fireEvent.mouseDown(hint)).toBe(false);
    fireEvent.click(hint);
    expect(onClick).toHaveBeenCalledOnce();
  });
});
