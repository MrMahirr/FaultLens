/**
 * Module-level registry for a non-modal companion region (such as a docked help panel) that stays
 * interactive beside open dialogs. Modal focus traps include it in their Tab cycle and the topmost
 * dialog exposes it via `aria-owns`.
 */

const stack: HTMLElement[] = [];
const listeners = new Set<() => void>();

function notify(): void {
  for (const listener of listeners) listener();
}

/** Registers `element` as the active companion and returns its unregister callback. */
export function registerCompanion(element: HTMLElement): () => void {
  stack.push(element);
  notify();

  let released = false;
  return () => {
    if (released) return;
    released = true;
    const index = stack.lastIndexOf(element);
    if (index !== -1) {
      stack.splice(index, 1);
      notify();
    }
  };
}

/** Returns the currently registered companion element, or `null` when none is registered. */
export function getCompanion(): HTMLElement | null {
  return stack.length > 0 ? stack[stack.length - 1] : null;
}

/** Calls `listener` after every change to the registered companion; returns the unsubscribe. */
export function subscribeCompanion(listener: () => void): () => void {
  listeners.add(listener);
  return () => {
    listeners.delete(listener);
  };
}
