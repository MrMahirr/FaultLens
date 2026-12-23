import type { Locator, Page } from "@playwright/test";
import { RING_STYLE, settle } from "./lensRing";

/**
 * Draws a fixed ring around `target` with its step number on the upper right corner, for the
 * screenshots. Like the lens ring it exists only while capturing.
 */
export async function placeMarker(page: Page, target: Locator, number: number): Promise<void> {
  await target.waitFor();
  await settle(target);
  const box = await target.boundingBox();
  if (!box) throw new Error(`The target of marker ${number} is not visible`);

  await page.evaluate(
    ({ box, number, ringStyle }) => {
      // Tighter than the lens ring, so rings of neighbouring targets do not cross.
      const PAD = 4;
      const BADGE = 26;
      const layer = (css: string) => {
        const element = document.createElement("div");
        element.setAttribute("aria-hidden", "true");
        element.style.cssText = `position:fixed;pointer-events:none;z-index:2147483646;${css}`;
        document.body.appendChild(element);
        return element;
      };
      const left = box.x - PAD;
      const top = box.y - PAD;
      const width = box.width + PAD * 2;
      const height = box.height + PAD * 2;
      layer(
        `left:${left}px;top:${top}px;width:${width}px;height:${height}px;` +
          `border-radius:${Math.min(height / 2, 24)}px;${ringStyle}`,
      );
      // Half outside the ring, so the badge stays off the text it numbers.
      const badge = layer(
        `left:${Math.min(left + width - BADGE / 3, window.innerWidth - BADGE - 2)}px;` +
          `top:${Math.max(top - (BADGE * 2) / 3, 2)}px;width:${BADGE}px;height:${BADGE}px;` +
          "box-sizing:border-box;border-radius:50%;display:grid;place-items:center;" +
          "background:var(--signal);color:var(--on-signal);border:2px solid var(--signal-ink);" +
          "font:700 13px/1 var(--font);",
      );
      badge.textContent = String(number);
    },
    { box, number, ringStyle: RING_STYLE },
  );
}
