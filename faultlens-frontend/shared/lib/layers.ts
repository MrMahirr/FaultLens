/**
 * Module-level stack of open modal layers (dialogs, drawers, panels).
 * Keyboard handlers (`Escape`, `Tab`) consult `isTopLayer` so only the topmost layer reacts.
 */

export type LayerToken = symbol;

const stack: LayerToken[] = [];
const listeners = new Set<() => void>();

function notify(): void {
  for (const listener of listeners) listener();
}

/** Registers a new layer on top of the stack and returns its unique token. */
export function pushLayer(): LayerToken {
  const token: LayerToken = Symbol("layer");
  stack.push(token);
  notify();
  return token;
}

/** Removes `token` from the stack; unknown or already-removed tokens are a no-op. */
export function removeLayer(token: LayerToken): void {
  const index = stack.indexOf(token);
  if (index !== -1) {
    stack.splice(index, 1);
    notify();
  }
}

/** Returns whether `token` is currently the topmost layer. */
export function isTopLayer(token: LayerToken): boolean {
  return stack.length > 0 && stack[stack.length - 1] === token;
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
  const known = new Set(stack);
  return () => stack.some((token) => !known.has(token));
}
