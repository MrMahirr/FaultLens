"use client";

import { useEffect, useRef, type ReactNode } from "react";
import { cn } from "@/shared/lib/utils";

interface AuthHeadingProps {
  children: ReactNode;
  className?: string;
  /**
   * Move keyboard/screen-reader focus to the heading when it mounts. Each auth state renders its
   * own heading, so a state change announces the new state and restarts reading at its top.
   */
  focusOnMount?: boolean;
}

/**
 * Page/state `<h1>` of the public auth screens. Programmatically focusable (`tabIndex=-1`) so
 * state transitions (form -> check your inbox, ready -> expired ...) can move focus to it. It is
 * not an interactive control, so it shows no focus ring (see `[data-focus-target]` in globals.css).
 */
export function AuthHeading({ children, className, focusOnMount = true }: AuthHeadingProps) {
  const ref = useRef<HTMLHeadingElement>(null);

  useEffect(() => {
    if (focusOnMount) ref.current?.focus();
  }, [focusOnMount]);

  return (
    <h1 ref={ref} tabIndex={-1} data-focus-target className={cn("h1", className)}>
      {children}
    </h1>
  );
}
