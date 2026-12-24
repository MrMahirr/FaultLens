/**
 * Module-level stack of open modal layers (dialogs, drawers, panels).
 * Keyboard handlers (`Escape`, `Tab`) consult `isTopLayer` so only the topmost layer reacts.
 */

export type LayerToken = symbol;

interface LayerEntry {
  token: LayerToken;
  element: HTMLElement | null;
}

const stack: LayerEntry[] = [];
const listeners = new Set<() => void>();

function notify(): void {
  for (const listener of listeners) listener();
}

/**
 * Registers a new layer on top of the stack and returns its unique token.
 * Passing `token` lets callers record it before subscribers run inside `notify`.
 */
export function pushLayer(
  element?: HTMLElement | null,
  token: LayerToken = Symbol("layer"),
): LayerToken {
  stack.push({ token, element: element ?? null });
  notify();
  return token;
}

/** Removes `token` from the stack; unknown or already-removed tokens are a no-op. */
export function removeLayer(token: LayerToken): void {
  const index = stack.findIndex((entry) => entry.token === token);
  if (index !== -1) {
    stack.splice(index, 1);
    notify();
  }
}

/** Returns whether `token` is currently the topmost layer. */
export function isTopLayer(token: LayerToken): boolean {
  return stack.length > 0 && stack[stack.length - 1].token === token;
}

/** Returns whether at least one modal layer is currently open. */
export function hasOpenLayer(): boolean {
  return stack.length > 0;
}

/** Returns the DOM element of the topmost layer, or `null` if none is open or recorded. */
export function getTopLayerElement(): HTMLElement | null {
  return stack.length > 0 ? stack[stack.length - 1].element : null;
}

/** Calls `listener` after every change of the stack; returns the unsubscribe. */
export function subscribeLayers(listener: () => void): () => void {
  listeners.add(listener);
  return () => {
    listeners.delete(listener);
  };
}

/** Returns a check for whether a layer opened after this call is still open. */
export function trackNewLayers(): () => boolean {
  const known = new Set(stack.map((entry) => entry.token));
  return () => stack.some((entry) => !known.has(entry.token));
}
