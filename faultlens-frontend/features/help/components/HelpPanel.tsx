"use client";

import {
  useEffect,
  useId,
  useLayoutEffect,
  useRef,
  useState,
  useSyncExternalStore,
  type KeyboardEvent as ReactKeyboardEvent,
  type SyntheticEvent,
} from "react";
import { createPortal } from "react-dom";
import { Info, X } from "lucide-react";
import { useLocale, useMessages, useTranslations } from "next-intl";
import { useCan, type Permission } from "@/features/auth/hooks/useCan";
import { useOptionalProject } from "@/features/workspaces/providers/ProjectProvider";
import { restoreFocusInside, useFocusTrap } from "@/shared/hooks/useFocusTrap";
import { useIsClient } from "@/shared/hooks/useIsClient";
import { useMotionAllowed } from "@/shared/hooks/useMotionAllowed";
import { registerCompanion } from "@/shared/lib/companion";
import { getTopLayerElement, hasOpenLayer } from "@/shared/lib/layers";
import { lockScroll } from "@/shared/lib/scrollLock";
import { sharedEffect } from "@/shared/lib/sharedEffect";
import { useUIStore } from "@/shared/store/ui.store";
import { useHelpModality } from "../hooks/useHelpModality";
import { useHelpPlayback } from "../hooks/useHelpPlayback";
import { useHelpTopic } from "../hooks/useHelpTopic";
import {
  getDockedPanelServerSnapshot,
  getDockedPanelSnapshot,
  subscribeDockedPanel,
} from "../lib/dockedPanel";
import { helpMedia } from "../lib/media";
import { HELP_TOPICS } from "../lib/topics";
import type { HelpTopicId } from "../types/help.types";
import { HelpMedia } from "./HelpMedia";
import { HelpProblems } from "./HelpProblems";
import { HelpSteps } from "./HelpSteps";

export interface HelpPanelProps {
  topic: HelpTopicId;
  onClose: () => void;
  modal: boolean;
}

function RoleNotice({ requires }: { requires: Permission }) {
  const inProject = useOptionalProject() !== null;
  const allowed = useCan(requires);
  const t = useTranslations("help.ui.roleNotice");
  if (!inProject || allowed) return null;

  return (
    <div className="banner c-info" role="note">
      <Info size={15} aria-hidden="true" />
      <p className="small">{t(requires)}</p>
    </div>
  );
}

/** Marks the document while a non-modal panel is open; app/styles then moves the page aside. */
const dockPage = sharedEffect(() => {
  document.documentElement.setAttribute("data-help-docked", "");
  return () => document.documentElement.removeAttribute("data-help-docked");
});

function stopPortalEvent(event: SyntheticEvent) {
  event.stopPropagation();
}

function HelpPanelPortal({ topic, onClose, modal: requestedModal }: HelpPanelProps) {
  const modal = useHelpModality(requestedModal);
  const isDocked = !modal && !requestedModal;
  const isHeldUnderDialog = requestedModal && !modal;
  const docked = useSyncExternalStore(
    subscribeDockedPanel,
    getDockedPanelSnapshot,
    getDockedPanelServerSnapshot,
  );
  const effectiveOverride = isDocked ? docked.topicOverride : null;
  const t = useTranslations("help.ui");
  const locale = useLocale();
  const theme = useUIStore((state) => state.theme);
  const topicsMessages = useMessages().help.topics;
  const motionAllowed = useMotionAllowed();

  const [prevTopic, setPrevTopic] = useState(topic);
  const [baseTopic, setBaseTopic] = useState(topic);
  if (topic !== prevTopic) {
    setPrevTopic(topic);
    setBaseTopic(topic);
  }

  const [prevOverride, setPrevOverride] = useState(effectiveOverride);
  const [overrideTopic, setOverrideTopic] = useState(effectiveOverride);
  if (effectiveOverride !== prevOverride) {
    setPrevOverride(effectiveOverride);
    setOverrideTopic(effectiveOverride);
  }

  const currentTopic = overrideTopic ?? baseTopic;
  const [navigationCount, setNavigationCount] = useState(0);

  const topicMeta = HELP_TOPICS[currentTopic];
  const topicText = useHelpTopic(currentTopic);
  const media = helpMedia(currentTopic, locale, theme);
  const playback = useHelpPlayback(currentTopic, media);
  const hasChapters = Boolean(media?.chapters && media.chapters.length > 0);
  const playableChapters =
    media?.kind === "video" && !playback.mediaFailed && hasChapters ? media.chapters : undefined;

  const panelRef = useRef<HTMLDivElement>(null);
  const titleRef = useRef<HTMLHeadingElement>(null);
  const closeButtonRef = useRef<HTMLButtonElement>(null);
  const openerRef = useRef<HTMLElement | null>(null);
  const modalRef = useRef(modal);
  const shouldRestoreOnUnmountRef = useRef(false);

  const panelId = useId();
  const titleId = useId();
  const relatedHeadingId = useId();

  useLayoutEffect(() => {
    modalRef.current = modal;
  }, [modal]);

  useLayoutEffect(() => {
    const panel = panelRef.current;
    const active = document.activeElement;
    openerRef.current = active instanceof HTMLElement && !panel?.contains(active) ? active : null;

    return () => {
      // Decide before DOM removal while `document.activeElement` still points inside the panel.
      shouldRestoreOnUnmountRef.current =
        modalRef.current || Boolean(panel?.contains(document.activeElement));
    };
  }, []);

  const isTop = useFocusTrap(panelRef, modal);

  // Before paint, so the panel never shows on top of the page or dialog it moves aside.
  useLayoutEffect(() => (isDocked ? dockPage() : undefined), [isDocked]);

  // Expose the docked panel to open dialog focus traps (Tab cycle) and `aria-owns`.
  useLayoutEffect(() => {
    if (!isDocked || !panelRef.current) return;
    return registerCompanion(panelRef.current);
  }, [isDocked]);

  // Declared after `useFocusTrap` so it runs last on unmount, returning focus to the last focused
  // element inside an open dialog or back to the help trigger when no dialog is open.
  useEffect(
    () => () => {
      if (!shouldRestoreOnUnmountRef.current) return;
      const topLayer = getTopLayerElement();
      if (topLayer && document.contains(topLayer)) {
        restoreFocusInside(topLayer);
        return;
      }
      const opener = openerRef.current;
      if (opener && document.contains(opener)) {
        opener.focus({ preventScroll: true });
      }
    },
    [],
  );

  // In non-modal mode, move focus into the panel on open (and keep it inside if modal turns off).
  useEffect(() => {
    if (modal) return;
    const root = panelRef.current;
    if (!root || root.contains(document.activeElement)) return;
    (closeButtonRef.current ?? root).focus({ preventScroll: true });
  }, [modal]);

  // When held non-modal under an open dialog below desktop width, move focus out of the
  // now-covered panel back into the topmost dialog.
  useEffect(() => {
    if (!isHeldUnderDialog) return;
    const root = panelRef.current;
    if (!root || !root.contains(document.activeElement)) return;
    const topLayer = getTopLayerElement();
    if (topLayer && document.contains(topLayer)) {
      restoreFocusInside(topLayer);
    }
  }, [isHeldUnderDialog]);

  // Modal mode: body scroll is locked, and Escape pressed with focus outside the panel closes it
  // when topmost on the layer stack. Escape from inside is handled by `handlePortalKeyDown`.
  useEffect(() => {
    if (!modal) return;
    const onKeyDown = (event: KeyboardEvent) => {
      if (event.key !== "Escape" || event.defaultPrevented || !isTop()) return;
      event.preventDefault();
      event.stopPropagation();
      onClose();
    };
    document.addEventListener("keydown", onKeyDown);
    const unlockScroll = lockScroll();
    return () => {
      document.removeEventListener("keydown", onKeyDown);
      unlockScroll();
    };
  }, [modal, onClose, isTop]);

  useLayoutEffect(() => {
    if (panelRef.current) {
      panelRef.current.scrollTop = 0;
    }
  }, [currentTopic]);

  useEffect(() => {
    if (navigationCount === 0) return;
    titleRef.current?.focus({ preventScroll: true });
  }, [navigationCount]);

  const handleSelectRelated = (nextTopic: HelpTopicId) => {
    if (effectiveOverride !== null) {
      setOverrideTopic(nextTopic);
    } else {
      setBaseTopic(nextTopic);
    }
    setNavigationCount((count) => count + 1);
  };

  // Stop React portal event bubbling so keydowns inside the panel never reach a host dialog/form.
  const handlePortalKeyDown = (event: ReactKeyboardEvent<HTMLDivElement>) => {
    if (event.key === "Escape") {
      // Non-modal Escape closes only from inside the panel, which is where this event comes from.
      if (!event.defaultPrevented && (!modal || isTop())) {
        event.preventDefault();
        onClose();
      }
      event.stopPropagation();
      return;
    }
    // Let Tab reach document when modal or while a dialog trap is active so `useFocusTrap` wraps it.
    if (event.key === "Tab" && (modal || hasOpenLayer())) return;
    event.stopPropagation();
  };

  const panelAnimation = motionAllowed ? "slide-in-right var(--t-2) var(--ease) both" : "none";
  const scrimAnimation = motionAllowed ? "fade var(--t-1) var(--ease) both" : "none";

  return createPortal(
    <div
      onClick={stopPortalEvent}
      onSubmit={stopPortalEvent}
      onKeyDown={handlePortalKeyDown}
      // Modal and docked (>= 1024 px): above .scrim (60) and the log drawer (50), below
      // HelpHint (75). Held non-modal under a dialog below 1024 px: z-50 so it stays behind it.
      className={
        modal
          ? "fixed inset-0 z-[65] flex justify-end"
          : isDocked
            ? "pointer-events-none fixed inset-0 z-[65] flex justify-end"
            : "pointer-events-none fixed inset-0 z-50 flex justify-end"
      }
    >
      {modal && (
        <div
          className="absolute inset-0"
          style={{ background: "var(--scrim)", animation: scrimAnimation }}
          onClick={onClose}
          aria-hidden="true"
        />
      )}

      <div
        ref={panelRef}
        id={panelId}
        role="dialog"
        aria-modal={modal ? "true" : undefined}
        aria-labelledby={titleId}
        tabIndex={-1}
        style={{ animation: panelAnimation, boxShadow: "var(--pop)" }}
        className="pointer-events-auto relative flex h-full w-full flex-col overflow-y-auto bg-bg-raised text-text-primary outline-none sm:w-[var(--help-panel-w)] sm:border-l sm:border-border-strong"
      >
        <div className="panel-h sticky top-0 z-10 flex-nowrap bg-bg-raised">
          <h2 ref={titleRef} id={titleId} tabIndex={-1} data-focus-target="" className="h2 min-w-0">
            {topicText.title}
          </h2>
          <button
            ref={closeButtonRef}
            type="button"
            onClick={onClose}
            aria-label={t("close")}
            className="btn btn-ghost btn-sm btn-icon shrink-0 [@media(max-width:760px)]:size-[44px]"
          >
            <X size={16} aria-hidden="true" />
          </button>
        </div>

        <div className="stack gap-5 p-5">
          {topicMeta?.requires && <RoleNotice requires={topicMeta.requires} />}

          <p className="small leading-relaxed text-text-secondary">{topicText.summary}</p>

          {media && (
            <HelpMedia
              key={currentTopic}
              entry={media}
              title={topicText.title}
              summary={topicText.summary}
              failed={playback.mediaFailed}
              videoRef={playback.videoRef}
              onPlay={playback.onPlay}
              onPause={playback.onPause}
              onTimeUpdate={playback.onTimeUpdate}
              onSeeked={playback.onSeeked}
              onEnded={playback.onEnded}
              onLoadedMetadata={playback.onLoadedMetadata}
              onError={playback.onError}
            />
          )}

          <HelpSteps
            topic={currentTopic}
            activeStep={playableChapters ? playback.activeStep : null}
            chapters={playableChapters}
            onSelect={playableChapters ? playback.selectStep : undefined}
          />

          <HelpProblems topic={currentTopic} />

          {topicMeta && topicMeta.related.length > 0 && (
            <section aria-labelledby={relatedHeadingId} className="stack gap-2.5">
              <h3 id={relatedHeadingId} className="h3 text-text-primary">
                {t("relatedHeading")}
              </h3>
              <ul className="m-0 flex list-none flex-wrap gap-2 p-0">
                {topicMeta.related.map((relatedId) => {
                  const relatedTitle = topicsMessages[relatedId]?.title ?? relatedId;
                  return (
                    <li key={relatedId} className="max-w-full">
                      <button
                        type="button"
                        onClick={() => handleSelectRelated(relatedId)}
                        className="btn btn-sm h-auto min-h-[var(--h-sm)] max-w-full whitespace-normal py-1 text-left [@media(max-width:760px)]:min-h-[44px]"
                      >
                        {relatedTitle}
                      </button>
                    </li>
                  );
                })}
              </ul>
            </section>
          )}
        </div>
      </div>
    </div>,
    document.body,
  );
}

/**
 * Right-hand contextual help drawer portaled to `document.body`.
 * Runs docked beside the page (and beside open dialogs) at desktop width, and modal below it.
 */
export function HelpPanel(props: HelpPanelProps) {
  const isClient = useIsClient();
  if (!isClient) return null;
  return <HelpPanelPortal {...props} />;
}
