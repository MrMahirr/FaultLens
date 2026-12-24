import type { Locator } from "@playwright/test";

/**
 * Brings `target` to the middle of the frame, away from the toasts in the lower corner; the lens
 * ring by itself only scrolls as far as the edge.
 */
export function centre(target: Locator): Promise<void> {
  return target.evaluate((element) =>
    element.scrollIntoView({ block: "center", behavior: "instant" }),
  );
}
