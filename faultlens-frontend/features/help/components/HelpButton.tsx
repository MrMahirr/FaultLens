"use client";

import {
  useCallback,
  useEffect,
  useId,
  useLayoutEffect,
  useRef,
  useState,
  useSyncExternalStore,
  type FocusEvent as ReactFocusEvent,
  type PointerEvent as ReactPointerEvent,
} from "react";
import { CircleQuestionMark } from "lucide-react";
import { useTranslations } from "next-intl";
import { DESKTOP_QUERY } from "@/shared/hooks/useMediaQuery";
import { cn } from "@/shared/lib/utils";
import { useHelpTopic } from "../hooks/useHelpTopic";
import {
  claimDockedPanel,
  closeDockedPanel,
  getDockedPanelServerSnapshot,
  getDockedPanelSnapshot,
  pushDockedTopicOverride,
  subscribeDockedPanel,
  type DockedTopicOverride,
} from "../lib/dockedPanel";
import type { HelpTopicId } from "../types/help.types";
import { HelpHint } from "./HelpHint";
import { HelpPanel } from "./HelpPanel";

const OPEN_DELAY_MS = 250;
const CLOSE_DELAY_MS = 150;

function isFocusVisible(element: HTMLElement): boolean {
  try {
    return element.matches(":focus-visible");
  } catch {
    return false;
  }
}

function getDesktopSnapshot(): boolean {
  return typeof window.matchMedia === "function" ? window.matchMedia(DESKTOP_QUERY).matches : true;
}

/** Holds the single docked-panel slot while a non-modal panel is mounted (client-only). */
function DockedPanelLease({ owner, onClose }: { owner: string; onClose: () => void }) {
  useLayoutEffect(() => claimDockedPanel(owner, onClose), [owner, onClose]);
  return null;
}

export interface HelpButtonProps {
  topic: HelpTopicId;
  className?: string;
}

/**
 * Contextual help trigger rendered beside a page or dialog title. Hovering or keyboard-focusing
 * reveals a short summary (`HelpHint`); clicking toggles the contextual `HelpPanel`.
 */
export function HelpButton({ topic, className }: HelpButtonProps) {
  const t = useTranslations("help.ui");
  const topicText = useHelpTopic(topic);
  const buttonId = useId();
  const descriptionId = useId();
  const buttonRef = useRef<HTMLButtonElement>(null);
  const topicRef = useRef(topic);
  const overrideRef = useRef<DockedTopicOverride | null>(null);
  const openTimerRef = useRef<ReturnType<typeof setTimeout> | null>(null);
  const closeTimerRef = useRef<ReturnType<typeof setTimeout> | null>(null);
  const ignoreFocusRef = useRef(false);

  const [hintOpen, setHintOpen] = useState(false);
  const [panelOpen, setPanelOpen] = useState(false);

  const docked = useSyncExternalStore(
    subscribeDockedPanel,
    getDockedPanelSnapshot,
    getDockedPanelServerSnapshot,
  );

  // Follow the `topic` prop in place if this button is overriding an open docked panel.
  useLayoutEffect(() => {
    topicRef.current = topic;
    overrideRef.current?.update(topic);
  }, [topic]);

  // A HelpButton mounted inside a dialog overrides any open docked panel's topic while mounted.
  useLayoutEffect(() => {
    if (!buttonRef.current?.closest('[aria-modal="true"]')) return;
    const handle = pushDockedTopicOverride(buttonId, topicRef.current);
    overrideRef.current = handle;
    return () => {
      handle.release();
      if (overrideRef.current === handle) {
        overrideRef.current = null;
      }
    };
  }, [buttonId]);

  const controllingExternalDocked =
    docked.owner !== null && docked.owner !== buttonId && docked.overrideOwner === buttonId;
  const expanded = panelOpen || controllingExternalDocked;

  const subscribeDesktop = useCallback(
    (onChange: () => void) => {
      if (!panelOpen || typeof window.matchMedia !== "function") return () => {};
      const mq = window.matchMedia(DESKTOP_QUERY);
      mq.addEventListener("change", onChange);
      return () => mq.removeEventListener("change", onChange);
    },
    [panelOpen],
  );

  const isDesktop = useSyncExternalStore(subscribeDesktop, getDesktopSnapshot, () => true);

  const clearOpenTimer = useCallback(() => {
    if (openTimerRef.current !== null) {
      clearTimeout(openTimerRef.current);
      openTimerRef.current = null;
    }
  }, []);

  const clearCloseTimer = useCallback(() => {
    if (closeTimerRef.current !== null) {
      clearTimeout(closeTimerRef.current);
      closeTimerRef.current = null;
    }
  }, []);

  const clearTimers = useCallback(() => {
    clearOpenTimer();
    clearCloseTimer();
  }, [clearOpenTimer, clearCloseTimer]);

  const closeHintNow = useCallback(() => {
    clearTimers();
    setHintOpen(false);
  }, [clearTimers]);

  const closePanel = useCallback(() => {
    // The closing panel gives focus back to the button; that focus must not reopen the hint.
    ignoreFocusRef.current = true;
    setPanelOpen(false);
  }, []);

  const dismissPanel = useCallback(() => {
    setPanelOpen(false);
  }, []);

  // Effects run after the closed panel's cleanup has moved focus, so only that focus is ignored.
  useEffect(() => {
    if (!panelOpen) ignoreFocusRef.current = false;
  }, [panelOpen]);

  const scheduleOpen = useCallback(() => {
    if (expanded) return;
    clearCloseTimer();
    if (hintOpen || openTimerRef.current !== null) return;
    openTimerRef.current = setTimeout(() => {
      openTimerRef.current = null;
      setHintOpen(true);
    }, OPEN_DELAY_MS);
  }, [expanded, hintOpen, clearCloseTimer]);

  const scheduleClose = useCallback(() => {
    clearOpenTimer();
    if (!hintOpen || closeTimerRef.current !== null) return;
    closeTimerRef.current = setTimeout(() => {
      closeTimerRef.current = null;
      setHintOpen(false);
    }, CLOSE_DELAY_MS);
  }, [hintOpen, clearOpenTimer]);

  useEffect(() => clearTimers, [clearTimers]);

  useEffect(() => {
    if (!hintOpen) return;

    // Capture phase ensures Escape dismisses only the hint before Modal's bubble-phase listener,
    // even when the pointer is hovering and focus lives elsewhere inside the dialog.
    const onKeyDown = (event: KeyboardEvent) => {
      if (event.key !== "Escape") return;
      event.preventDefault();
      event.stopPropagation();
      closeHintNow();
    };

    const onScroll = (event: Event) => {
      const button = buttonRef.current;
      const target = event.target;
      // A page scroll is dispatched on `document`, which contains the button as well.
      if (button && target instanceof Node && target.contains(button)) closeHintNow();
    };

    const onResize = () => {
      closeHintNow();
    };

    document.addEventListener("keydown", onKeyDown, true);
    window.addEventListener("scroll", onScroll, true);
    window.addEventListener("resize", onResize);

    return () => {
      document.removeEventListener("keydown", onKeyDown, true);
      window.removeEventListener("scroll", onScroll, true);
      window.removeEventListener("resize", onResize);
    };
  }, [hintOpen, closeHintNow]);

  const onButtonPointerDown = (event: ReactPointerEvent<HTMLButtonElement>) => {
    if (event.pointerType === "touch") {
      closeHintNow();
    }
  };

  const onButtonPointerEnter = (event: ReactPointerEvent<HTMLButtonElement>) => {
    if (event.pointerType === "touch") {
      clearOpenTimer();
      return;
    }
    scheduleOpen();
  };

  const onButtonPointerLeave = (event: ReactPointerEvent<HTMLButtonElement>) => {
    if (event.pointerType === "touch") return;
    if (buttonRef.current && isFocusVisible(buttonRef.current)) return;
    scheduleClose();
  };

  const onHintPointerEnter = (event: ReactPointerEvent<HTMLDivElement>) => {
    if (event.pointerType === "touch") return;
    clearCloseTimer();
  };

  const onHintPointerLeave = (event: ReactPointerEvent<HTMLDivElement>) => {
    if (event.pointerType === "touch") return;
    if (buttonRef.current && isFocusVisible(buttonRef.current)) return;
    scheduleClose();
  };

  const onFocus = (event: ReactFocusEvent<HTMLButtonElement>) => {
    if (!ignoreFocusRef.current && isFocusVisible(event.currentTarget)) {
      scheduleOpen();
    }
  };

  const onBlur = () => {
    closeHintNow();
  };

  const openPanel = () => {
    // Ensure this trigger is the active element before HelpPanel captures its focus opener,
    // even on browsers where clicking a button does not move focus first.
    if (document.activeElement !== buttonRef.current) {
      buttonRef.current?.focus({ preventScroll: true });
    }
    closeHintNow();
    setPanelOpen(true);
  };

  const onClick = () => {
    if (controllingExternalDocked) {
      closeHintNow();
      // Keep focus on the clicked dialog button so the closing external panel leaves it there.
      if (document.activeElement !== buttonRef.current) {
        ignoreFocusRef.current = true;
        buttonRef.current?.focus({ preventScroll: true });
        ignoreFocusRef.current = false;
      }
      closeDockedPanel();
      return;
    }
    if (!panelOpen) {
      openPanel();
    } else {
      closeHintNow();
      closePanel();
    }
  };

  const modal = !isDesktop;

  return (
    <>
      <button
        ref={buttonRef}
        type="button"
        data-autofocus-skip=""
        aria-label={t("buttonLabel", { topic: topicText.title })}
        aria-haspopup="dialog"
        aria-expanded={expanded}
        aria-describedby={descriptionId}
        onPointerDown={onButtonPointerDown}
        onPointerEnter={onButtonPointerEnter}
        onPointerLeave={onButtonPointerLeave}
        onFocus={onFocus}
        onBlur={onBlur}
        onClick={onClick}
        className={cn(
          "btn btn-ghost btn-sm btn-icon relative shrink-0",
          // Expand touch hit area to 44 px at <=760 px without inflating the header's visual size.
          "[@media(max-width:760px)]:before:content-['']",
          "[@media(max-width:760px)]:before:absolute",
          "[@media(max-width:760px)]:before:left-1/2",
          "[@media(max-width:760px)]:before:top-1/2",
          "[@media(max-width:760px)]:before:-translate-x-1/2",
          "[@media(max-width:760px)]:before:-translate-y-1/2",
          "[@media(max-width:760px)]:before:size-[44px]",
          className,
        )}
      >
        <CircleQuestionMark size={16} aria-hidden="true" />
      </button>

      {/* Always mounted so screen readers get the summary immediately on focus; aria-hidden keeps
          browse-mode navigation from reading it a second time while aria-describedby still does. */}
      <span id={descriptionId} className="sr-only" aria-hidden="true">
        {topicText.summary}
      </span>

      {hintOpen && !expanded && (
        <HelpHint
          anchorRef={buttonRef}
          summary={topicText.summary}
          onClick={openPanel}
          onPointerEnter={onHintPointerEnter}
          onPointerLeave={onHintPointerLeave}
        />
      )}

      {panelOpen && <HelpPanel topic={topic} onClose={closePanel} modal={modal} />}
      {panelOpen && !modal && <DockedPanelLease owner={buttonId} onClose={dismissPanel} />}
    </>
  );
}
