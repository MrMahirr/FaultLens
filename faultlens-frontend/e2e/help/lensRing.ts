import type { Locator, Page } from "@playwright/test";

const GLIDE_MS = 320;

/** The look shared by the gliding ring of the videos and the fixed rings of the screenshots. */
export const RING_STYLE =
  "box-sizing:border-box;border:2px solid var(--signal-ink);" +
  "box-shadow:0 0 0 4px color-mix(in srgb,var(--signal-ink) 16%,transparent),0 6px 20px rgb(0 0 0 / 0.22);";

interface LensRingApi {
  move(target: Element, glideMs: number): void;
}

type LensRingWindow = Window & { __faultlensLensRing?: LensRingApi };

/**
 * Runs inside the page: a smaller version of the landing lens (ring and handle) that follows one
 * element. It exists only while recording and never enters application code. Only `transform` and
 * `opacity` are animated; the loop keeps the ring on its target while the layout moves under it.
 */
function installLensRing(ringStyle: string): void {
  const owner = window as LensRingWindow;
  if (owner.__faultlensLensRing) return;

  const PAD = 6;
  const MAX_RADIUS = 24;
  const layer = (css: string): HTMLDivElement => {
    const element = document.createElement("div");
    element.setAttribute("aria-hidden", "true");
    element.dataset.helpLens = "";
    element.style.cssText = `position:fixed;top:0;left:0;pointer-events:none;z-index:2147483646;opacity:0;transition:opacity 200ms ease;${css}`;
    document.body.appendChild(element);
    return element;
  };
  const ring = layer(`transform-origin:0 0;${ringStyle}`);
  const handle = layer(
    "width:18px;height:4px;border-radius:999px;background:var(--signal-ink);transform-origin:0 50%;",
  );

  type Box = { x: number; y: number; w: number; h: number };
  let target: Element | null = null;
  let current: Box | null = null;
  let from: Box | null = null;
  let startedAt = 0;
  let duration = 0;

  const boxOf = (element: Element): Box => {
    const rect = element.getBoundingClientRect();
    const x = Math.max(rect.left - PAD, 2);
    const y = Math.max(rect.top - PAD, 2);
    return {
      x,
      y,
      w: Math.min(rect.right + PAD, window.innerWidth - 2) - x,
      h: Math.min(rect.bottom + PAD, window.innerHeight - 2) - y,
    };
  };

  const frame = (now: number) => {
    requestAnimationFrame(frame);
    if (!target) return;
    if (!target.isConnected) {
      ring.style.opacity = "0";
      handle.style.opacity = "0";
      target = null;
      current = null;
      return;
    }
    const to = boxOf(target);
    const progress = from && duration > 0 ? Math.min((now - startedAt) / duration, 1) : 1;
    const eased = 1 - (1 - progress) ** 3;
    const mix = (a: number, b: number) => a + (b - a) * eased;
    const box = from
      ? {
          x: mix(from.x, to.x),
          y: mix(from.y, to.y),
          w: mix(from.w, to.w),
          h: mix(from.h, to.h),
        }
      : to;
    if (progress === 1) from = null;
    current = box;

    const radius = Math.min(to.h / 2, MAX_RADIUS);
    ring.style.width = `${to.w}px`;
    ring.style.height = `${to.h}px`;
    ring.style.borderRadius = `${radius}px`;
    ring.style.transform = `translate(${box.x}px, ${box.y}px) scale(${box.w / to.w}, ${box.h / to.h})`;
    // The handle starts where the lower right corner of the ring is at 45 degrees.
    const inset = radius * (1 - Math.SQRT1_2) + 1;
    handle.style.transform = `translate(${box.x + box.w - inset}px, ${box.y + box.h - inset - 2}px) rotate(45deg)`;
    ring.style.opacity = "1";
    handle.style.opacity = "1";
  };
  requestAnimationFrame(frame);

  owner.__faultlensLensRing = {
    move(element, glideMs) {
      from = current;
      target = element;
      startedAt = performance.now();
      duration = glideMs;
    },
  };
}

/** Waits until the element stops moving (dialog entrance, smooth scroll, tab transition). */
export async function settle(target: Locator): Promise<void> {
  await target.evaluate(
    (element) =>
      new Promise<void>((resolve) => {
        let previous = "";
        let stableFrames = 0;
        const check = () => {
          const { x, y, width, height } = element.getBoundingClientRect();
          const next = [x, y, width, height].map(Math.round).join(",");
          stableFrames = next === previous ? stableFrames + 1 : 0;
          previous = next;
          if (stableFrames >= 4) resolve();
          else requestAnimationFrame(check);
        };
        check();
      }),
  );
}

/** Scrolls `target` into view and glides the lens ring around it. */
export async function moveLensRing(page: Page, target: Locator, animate: boolean): Promise<void> {
  await target.waitFor();
  await target.evaluate((element, smooth) => {
    element.scrollIntoView({ block: "nearest", behavior: smooth ? "smooth" : "instant" });
  }, animate);
  await settle(target);
  await page.evaluate(installLensRing, RING_STYLE);
  await target.evaluate(
    (element, glideMs) => (window as LensRingWindow).__faultlensLensRing?.move(element, glideMs),
    animate ? GLIDE_MS : 0,
  );
}
