/**
 * Reference-counted lock on the page's scrolling, shared by every overlay. Saving and restoring
 * `body.style.overflow` per overlay leaves the page stuck when they close out of order.
 */

let lockCount = 0;
let previousOverflow = "";

/** Locks body scrolling and returns the release; calling a release twice has no effect. */
export function lockScroll(): () => void {
  if (lockCount === 0) {
    previousOverflow = document.body.style.overflow;
    document.body.style.overflow = "hidden";
  }
  lockCount += 1;

  let released = false;
  return () => {
    if (released) return;
    released = true;
    lockCount -= 1;
    if (lockCount === 0) document.body.style.overflow = previousOverflow;
  };
}
