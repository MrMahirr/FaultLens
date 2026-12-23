"use client";

import {
  useLayoutEffect,
  useRef,
  type PointerEvent as ReactPointerEvent,
  type RefObject,
} from "react";
import { createPortal } from "react-dom";
import { useTranslations } from "next-intl";
import { useIsClient } from "@/shared/hooks/useIsClient";
import { useMotionAllowed } from "@/shared/hooks/useMotionAllowed";
import { placeHint } from "../lib/placeHint";

export interface HelpHintProps {
  id: string;
  anchorRef: RefObject<HTMLElement | null>;
  summary: string;
  onPointerEnter: (event: ReactPointerEvent<HTMLDivElement>) => void;
  onPointerLeave: (event: ReactPointerEvent<HTMLDivElement>) => void;
  onMouseEnter: () => void;
  onMouseLeave: () => void;
}

function HelpHintPortal({
  id,
  anchorRef,
  summary,
  onPointerEnter,
  onPointerLeave,
  onMouseEnter,
  onMouseLeave,
}: HelpHintProps) {
  const t = useTranslations("help.ui");
  const motionAllowed = useMotionAllowed();
  const hintRef = useRef<HTMLDivElement>(null);
  const clickForSteps = t("clickForSteps");
  const animation = motionAllowed ? "pop var(--t-1) var(--ease) both" : "none";

  // Position imperatively before paint so there is no layout jump or extra render.
  useLayoutEffect(() => {
    const anchor = anchorRef.current;
    const hint = hintRef.current;
    if (!anchor || !hint) return;

    const anchorRect = anchor.getBoundingClientRect();
    const hintRect = hint.getBoundingClientRect();
    const placement = placeHint(
      anchorRect,
      { width: hintRect.width, height: hintRect.height },
      { width: window.innerWidth, height: window.innerHeight },
    );

    hint.style.top = `${placement.top}px`;
    hint.style.left = `${placement.left}px`;
    hint.dataset.side = placement.side;
  }, [anchorRef, summary, clickForSteps]);

  return createPortal(
    <div
      ref={hintRef}
      id={id}
      role="tooltip"
      onPointerEnter={onPointerEnter}
      onPointerLeave={onPointerLeave}
      onMouseEnter={onMouseEnter}
      onMouseLeave={onMouseLeave}
      style={{ animation }}
      // z-75 stays above dialogs (.scrim / .modal at z-60) and toasts (z-70).
      className="fixed z-[75] w-[min(280px,calc(100vw-16px))] rounded-xl border border-border-strong bg-bg-raised px-3 py-2.5 text-left shadow-lg"
    >
      <p className="small text-text-primary leading-snug">{summary}</p>
      <p className="mt-1.5 xs text-text-muted">{clickForSteps}</p>
    </div>,
    document.body,
  );
}

/**
 * Hoverable contextual help summary portaled into `document.body` so scrollable containers
 * and dialogs never clip it.
 */
export function HelpHint(props: HelpHintProps) {
  const isClient = useIsClient();
  if (!isClient) return null;
  return <HelpHintPortal {...props} />;
}
