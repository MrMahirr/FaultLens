"use client";

import { useCallback, useEffect, useRef, type RefObject } from "react";
import { getCompanion } from "@/shared/lib/companion";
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

/** Moves focus to the first non-skipped focusable inside `root`, falling back to `root`. */
export function focusInside(root: HTMLElement): void {
  const items = focusables(root);
  const target = items.find((el) => !el.hasAttribute("data-autofocus-skip")) ?? items[0] ?? root;
  target.focus({ preventScroll: true });
}

function isHiddenOrInert(el: HTMLElement, root: HTMLElement): boolean {
  for (let node: HTMLElement | null = el; node && node !== root; node = node.parentElement) {
    if (node.hidden || node.hasAttribute("inert") || node.getAttribute("aria-hidden") === "true") {
      return true;
    }
    const style = window.getComputedStyle(node);
    if (
      style.display === "none" ||
      style.visibility === "hidden" ||
      style.visibility === "collapse"
    ) {
      return true;
    }
  }
  return false;
}

function isRestorableTarget(el: HTMLElement, root: HTMLElement): boolean {
  if (!el.isConnected || !root.contains(el)) return false;
  if (el.matches(':disabled, input[type="hidden"]')) return false;
  if (isHiddenOrInert(el, root)) return false;
  return true;
}

/**
 * Moves focus back to the element that last held focus inside `root`, falling back to
 * `focusInside(root)` when none was recorded or that element is gone, disabled, or hidden.
 */
export function restoreFocusInside(root: HTMLElement): void {
  const saved = lastDialogFocus.get(root);
  if (saved && isRestorableTarget(saved, root)) {
    saved.focus({ preventScroll: true });
    if (document.activeElement === saved) return;
  }
  focusInside(root);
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
/** Last element that held focus inside each modal dialog, so companion panels can return to it. */
const lastDialogFocus = new WeakMap<Element, HTMLElement>();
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
      if (dialog) {
        if (!focusOrigins.has(dialog) && lastFocused && !dialog.contains(lastFocused)) {
          focusOrigins.set(dialog, lastFocused);
        }
        if (target !== dialog) {
          lastDialogFocus.set(dialog, target);
        }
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
    const token: LayerToken = Symbol("layer");
    // Set before `pushLayer` notifies subscribers so `isTop()` is already accurate inside them.
    layerRef.current = token;
    pushLayer(ref.current, token);
    return () => {
      if (layerRef.current === token) {
        layerRef.current = null;
      }
      removeLayer(token);
    };
  }, [active, ref]);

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
      if (initialFocus?.current) {
        initialFocus.current.focus({ preventScroll: true });
      } else {
        focusInside(root);
      }
    }

    const onKeyDown = (e: KeyboardEvent) => {
      if (e.key !== "Tab" || !isTop()) return;
      const rawCompanion = getCompanion();
      const companion =
        rawCompanion &&
        rawCompanion !== root &&
        !root.contains(rawCompanion) &&
        document.contains(rawCompanion)
          ? rawCompanion
          : null;
      const dialogItems = focusables(root);
      const companionItems = companion ? focusables(companion) : [];
      if (dialogItems.length === 0 && companionItems.length === 0) {
        e.preventDefault();
        root.focus();
        return;
      }

      const current = document.activeElement as HTMLElement | null;
      const inDialog = Boolean(current && root.contains(current));
      const inCompanion = Boolean(current && companion?.contains(current));
      let target: HTMLElement | undefined;

      if (!current || (!inDialog && !inCompanion)) {
        const all = [...dialogItems, ...companionItems];
        target = e.shiftKey ? all[all.length - 1] : all[0];
      } else {
        const localItems = inCompanion ? companionItems : dialogItems;
        const otherItems = inCompanion ? dialogItems : companionItems;
        const nextAcross = otherItems[0] ?? localItems[0];
        const prevAcross = otherItems[otherItems.length - 1] ?? localItems[localItems.length - 1];

        if (!localItems.includes(current)) {
          // The container or a heading with tabIndex -1: the browser's own Tab from there could
          // leave the dialog, so the target is picked here.
          target = e.shiftKey
            ? (previousInDocument(localItems, current) ?? prevAcross)
            : (nextInDocument(localItems, current) ?? nextAcross);
        } else if (e.shiftKey && current === localItems[0]) {
          target = prevAcross;
        } else if (!e.shiftKey && current === localItems[localItems.length - 1]) {
          target = nextAcross;
        }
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
