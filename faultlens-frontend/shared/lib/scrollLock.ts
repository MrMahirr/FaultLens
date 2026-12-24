import { sharedEffect } from "./sharedEffect";

/**
 * Locks body scrolling and returns the release. Shared by every overlay: saving and restoring
 * `body.style.overflow` per overlay leaves the page stuck when they close out of order.
 */
export const lockScroll = sharedEffect(() => {
  const previousOverflow = document.body.style.overflow;
  document.body.style.overflow = "hidden";
  return () => {
    document.body.style.overflow = previousOverflow;
  };
});
