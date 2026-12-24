/** Minimum distance in pixels between the hint and any edge of the viewport. */
export const HINT_VIEWPORT_MARGIN = 8;

/** Vertical gap in pixels between the trigger button and the hint. */
export const HINT_ANCHOR_GAP = 8;

export interface HintAnchorRect {
  top: number;
  bottom: number;
  left: number;
  right: number;
  width: number;
  height: number;
}

export interface HintSize {
  width: number;
  height: number;
}

export interface HintViewport {
  width: number;
  height: number;
}

export interface HintPlacement {
  top: number;
  left: number;
  side: "top" | "bottom";
}

/**
 * Computes fixed viewport coordinates for `HelpHint` relative to its trigger button.
 * Prefers placing the hint below the anchor, flips above when space below is insufficient,
 * and clamps horizontally (and vertically if cramped) within an 8 px viewport margin.
 */
export function placeHint(
  anchor: HintAnchorRect,
  size: HintSize,
  viewport: HintViewport,
): HintPlacement {
  const margin = HINT_VIEWPORT_MARGIN;
  const gap = HINT_ANCHOR_GAP;
  const spaceBelow = viewport.height - anchor.bottom - margin;
  const spaceAbove = anchor.top - margin;
  const neededHeight = size.height + gap;

  let side: "top" | "bottom";
  if (spaceBelow >= neededHeight) {
    side = "bottom";
  } else if (spaceAbove >= neededHeight) {
    side = "top";
  } else {
    side = spaceBelow >= spaceAbove ? "bottom" : "top";
  }

  const rawTop = side === "bottom" ? anchor.bottom + gap : anchor.top - gap - size.height;
  const maxTop = Math.max(margin, viewport.height - size.height - margin);
  const top = Math.min(Math.max(Math.round(rawTop), margin), Math.floor(maxTop));

  const idealLeft = anchor.left + anchor.width / 2 - size.width / 2;
  const maxLeft = Math.max(margin, viewport.width - size.width - margin);
  const left = Math.min(Math.max(Math.round(idealLeft), margin), Math.floor(maxLeft));

  return { top, left, side };
}
