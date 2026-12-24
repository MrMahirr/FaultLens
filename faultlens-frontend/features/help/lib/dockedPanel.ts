/**
 * Tracks the single open non-modal (docked) help panel so at most one stays open at a time.
 * Claiming the slot closes any previous holder; releasing only clears the slot if still held.
 */
let activeClose: (() => void) | null = null;

export function claimDockedPanel(close: () => void): () => void {
  const previous = activeClose;
  activeClose = close;
  if (previous && previous !== close) {
    previous();
  }

  return () => {
    if (activeClose === close) {
      activeClose = null;
    }
  };
}
