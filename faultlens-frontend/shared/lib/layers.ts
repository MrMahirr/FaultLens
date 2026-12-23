/**
 * Module-level stack of open modal layers (dialogs, drawers, panels).
 * Keyboard handlers (`Escape`, `Tab`) consult `isTopLayer` so only the topmost layer reacts.
 */

export type LayerToken = symbol;

const stack: LayerToken[] = [];

/** Registers a new layer on top of the stack and returns its unique token. */
export function pushLayer(): LayerToken {
  const token: LayerToken = Symbol("layer");
  stack.push(token);
  return token;
}

/** Removes `token` from the stack; unknown or already-removed tokens are a no-op. */
export function removeLayer(token: LayerToken): void {
  const index = stack.indexOf(token);
  if (index !== -1) {
    stack.splice(index, 1);
  }
}

/** Returns whether `token` is currently the topmost layer. */
export function isTopLayer(token: LayerToken): boolean {
  return stack.length > 0 && stack[stack.length - 1] === token;
}
