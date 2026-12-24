import { describe, expect, it } from "vitest";
import { HINT_ANCHOR_GAP, HINT_VIEWPORT_MARGIN, placeHint } from "./placeHint";
import type { HintAnchorRect } from "./placeHint";

function rect(left: number, top: number, width = 30, height = 30): HintAnchorRect {
  return { left, top, width, height, right: left + width, bottom: top + height };
}

describe("placeHint", () => {
  const hintSize = { width: 280, height: 96 };

  it("places the hint below the anchor when there is room below", () => {
    const anchor = rect(300, 48);
    const result = placeHint(anchor, hintSize, { width: 1280, height: 800 });

    expect(result.side).toBe("bottom");
    expect(result.top).toBe(anchor.bottom + HINT_ANCHOR_GAP);
    expect(result.left).toBe(300 + 15 - 140);
  });

  it("flips the hint above the anchor when space below is insufficient", () => {
    const anchor = rect(300, 720);
    const result = placeHint(anchor, hintSize, { width: 1280, height: 800 });

    expect(result.side).toBe("top");
    expect(result.top).toBe(anchor.top - HINT_ANCHOR_GAP - hintSize.height);
  });

  it("keeps an 8 px margin from the left edge", () => {
    const anchor = rect(4, 48);
    const result = placeHint(anchor, hintSize, { width: 1280, height: 800 });

    expect(result.left).toBe(HINT_VIEWPORT_MARGIN);
  });

  it("keeps an 8 px margin from the right edge", () => {
    const viewport = { width: 1280, height: 800 };
    const anchor = rect(1244, 48);
    const result = placeHint(anchor, hintSize, viewport);

    expect(result.left + hintSize.width).toBe(viewport.width - HINT_VIEWPORT_MARGIN);
  });

  it("never overflows horizontally on a 320 px wide viewport", () => {
    const viewport = { width: 320, height: 568 };
    const anchors = [rect(0, 48), rect(145, 48), rect(290, 48)];

    for (const anchor of anchors) {
      const result = placeHint(anchor, hintSize, viewport);
      expect(result.left).toBeGreaterThanOrEqual(HINT_VIEWPORT_MARGIN);
      expect(result.left + hintSize.width).toBeLessThanOrEqual(
        viewport.width - HINT_VIEWPORT_MARGIN,
      );
    }
  });

  it("clamps vertically inside the viewport when neither side has full room", () => {
    const viewport = { width: 1024, height: 140 };
    const anchor = rect(400, 50);
    const result = placeHint(anchor, hintSize, viewport);

    expect(result.top).toBeGreaterThanOrEqual(HINT_VIEWPORT_MARGIN);
    expect(result.top + hintSize.height).toBeLessThanOrEqual(
      viewport.height - HINT_VIEWPORT_MARGIN,
    );
  });
});
