/**
 * Shares one global side effect among any number of holders: `apply` runs for the first one and
 * its undo after the last release, in whatever order they release. Returns the acquire function;
 * calling one of its releases twice has no effect.
 */
export function sharedEffect(apply: () => () => void): () => () => void {
  let holders = 0;
  let undo: (() => void) | undefined;

  return () => {
    if (holders === 0) undo = apply();
    holders += 1;

    let released = false;
    return () => {
      if (released) return;
      released = true;
      holders -= 1;
      if (holders === 0) undo?.();
    };
  };
}
