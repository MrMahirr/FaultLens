"use client";

import { useCallback, useEffect, useRef, type RefObject } from "react";
import { isTopLayer, pushLayer, removeLayer, type LayerToken } from "@/shared/lib/layers";

const FOCUSABLE = [
  "a[href]",
  "button:not([disabled])",
  "input:not([disabled]):not([type=hidden])",
  "select:not([disabled])",
  "textarea:not([disabled])",
  "video[controls]",
  "[tabindex]:not([tabindex='-1'])",
].join(",");

function focusables(root: HTMLElement): HTMLElement[] {
  return Array.from(root.querySelectorAll<HTMLElement>(FOCUSABLE)).filter(
    (el) => !el.hasAttribute("inert") && el.getAttribute("aria-hidden") !== "true",
  );
}

/** The first of `items` (in document order) that comes after `from`. */
function nextInDocument(items: HTMLElement[], from: Node): HTMLElement | undefined {
  return items.find((el) => from.compareDocumentPosition(el) & Node.DOCUMENT_POSITION_FOLLOWING);
}

/** The last of `items` (in document order) that comes before `from`. */
function previousInDocument(items: HTMLElement[], from: Node): HTMLElement | undefined {
  return items.findLast(
    (el) => from.compareDocumentPosition(el) & Node.DOCUMENT_POSITION_PRECEDING,
  );
}

/**
 * Where focus came from when it first entered each dialog. A field with `autoFocus` takes focus
 * while the dialog mounts, before any effect of the hook runs, so by then `document.activeElement`
 * is already inside the dialog and no longer names the element to give focus back to. This is noted
 * on the way in instead, at `focusin`, per dialog (so a dialog opened from another one returns to
 * its own opener).
 */
const focusOrigins = new WeakMap<Element, HTMLElement>();
let lastFocused: HTMLElement | null = null;
let tracking = false;

function trackFocusOrigins() {
  if (tracking || typeof document === "undefined") return;
  tracking = true;
  document.addEventListener(
    "focusin",
    (event) => {
      const target = event.target;
      if (!(target instanceof HTMLElement)) return;
      const dialog = target.closest('[aria-modal="true"]');
      if (dialog && !focusOrigins.has(dialog) && lastFocused && !dialog.contains(lastFocused)) {
        focusOrigins.set(dialog, lastFocused);
      }
      lastFocused = target;
    },
    true,
  );
}

// From the first import on, so the opener is known before any dialog mounts.
trackFocusOrigins();

/**
 * Keeps keyboard focus inside `ref` while `active`: registers the dialog on the layer stack,
 * moves focus in on open (to `initialFocus`, else the first focusable without
 * `data-autofocus-skip`, else the first focusable, else the container; an autoFocus field that
 * already holds focus inside wins), wraps Tab / Shift+Tab while topmost, and returns focus to
 * the previously focused element on close. Layers stack in the order they become active, so a
 * dialog nested in another one must open after it. Returns a stable callback reporting whether
 * this layer is currently topmost.
 */
export function useFocusTrap(
  ref: RefObject<HTMLElement | null>,
  active: boolean,
  initialFocus?: RefObject<HTMLElement | null>,
): () => boolean {
  const layerRef = useRef<LayerToken | null>(null);

  // Layer registration depends only on `active` so re-renders with new callbacks keep the order.
  useEffect(() => {
    if (!active) return;
    const token = pushLayer();
    layerRef.current = token;
    return () => {
      removeLayer(token);
      if (layerRef.current === token) {
        layerRef.current = null;
      }
    };
  }, [active]);

  const isTop = useCallback(() => layerRef.current !== null && isTopLayer(layerRef.current), []);

  useEffect(() => {
    if (!active) return;
    const root = ref.current;
    if (!root) return;
    trackFocusOrigins();
    const focused = document.activeElement as HTMLElement | null;
    // Focus already inside (an autoFocus field): the opener is the element focus came from.
    const previous =
      focused && root.contains(focused) ? (focusOrigins.get(root) ?? focused) : focused;

    // A field with autoFocus already took focus inside: keep it rather than jumping to the
    // first focusable (usually the close button).
    const alreadyInside = root.contains(document.activeElement) && document.activeElement !== root;
    if (!alreadyInside) {
      const items = focusables(root);
      const defaultTarget =
        items.find((el) => !el.hasAttribute("data-autofocus-skip")) ?? items[0] ?? root;
      const target = initialFocus?.current ?? defaultTarget;
      target.focus({ preventScroll: true });
    }

    const onKeyDown = (e: KeyboardEvent) => {
      if (e.key !== "Tab" || !isTop()) return;
      const items = focusables(root);
      if (items.length === 0) {
        e.preventDefault();
        root.focus();
        return;
      }
      const first = items[0];
      const last = items[items.length - 1];
      const current = document.activeElement as HTMLElement | null;
      let target: HTMLElement | undefined;
      if (!current || !root.contains(current)) {
        target = e.shiftKey ? last : first;
      } else if (!items.includes(current)) {
        // The container or a heading with tabIndex -1: the browser's own Tab from there could
        // leave the dialog, so the target is picked here.
        target = e.shiftKey
          ? (previousInDocument(items, current) ?? last)
          : (nextInDocument(items, current) ?? first);
      } else if (current === (e.shiftKey ? first : last)) {
        target = e.shiftKey ? last : first;
      }
      if (target) {
        e.preventDefault();
        target.focus();
      }
    };

    document.addEventListener("keydown", onKeyDown);
    return () => {
      document.removeEventListener("keydown", onKeyDown);
      if (previous && document.contains(previous)) previous.focus({ preventScroll: true });
    };
  }, [active, ref, initialFocus, isTop]);

  return isTop;
}
