"use client";

import { useEffect, type RefObject } from "react";

const FOCUSABLE = [
  "a[href]",
  "button:not([disabled])",
  "input:not([disabled]):not([type=hidden])",
  "select:not([disabled])",
  "textarea:not([disabled])",
  "[tabindex]:not([tabindex='-1'])",
].join(",");

function focusables(root: HTMLElement): HTMLElement[] {
  return Array.from(root.querySelectorAll<HTMLElement>(FOCUSABLE)).filter(
    (el) => !el.hasAttribute("inert") && el.getAttribute("aria-hidden") !== "true",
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
 * Keeps keyboard focus inside `ref` while `active`: moves focus in on open (to
 * `initialFocus`, else the first focusable, else the container; an autoFocus field that
 * already holds focus inside wins), wraps Tab / Shift+Tab, and
 * returns focus to the previously focused element on close.
 */
export function useFocusTrap(
  ref: RefObject<HTMLElement | null>,
  active: boolean,
  initialFocus?: RefObject<HTMLElement | null>,
) {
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
      const target = initialFocus?.current ?? focusables(root)[0] ?? root;
      target.focus({ preventScroll: true });
    }

    const onKeyDown = (e: KeyboardEvent) => {
      if (e.key !== "Tab") return;
      const items = focusables(root);
      if (items.length === 0) {
        e.preventDefault();
        root.focus();
        return;
      }
      const first = items[0];
      const last = items[items.length - 1];
      const current = document.activeElement;
      if (e.shiftKey && (current === first || !root.contains(current))) {
        e.preventDefault();
        last.focus();
      } else if (!e.shiftKey && (current === last || !root.contains(current))) {
        e.preventDefault();
        first.focus();
      }
    };

    document.addEventListener("keydown", onKeyDown);
    return () => {
      document.removeEventListener("keydown", onKeyDown);
      if (previous && document.contains(previous)) previous.focus({ preventScroll: true });
    };
  }, [active, ref, initialFocus]);
}
