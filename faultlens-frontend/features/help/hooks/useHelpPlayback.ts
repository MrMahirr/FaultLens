"use client";

import { useCallback, useLayoutEffect, useRef, useState, type RefObject } from "react";
import { stepAt } from "../lib/media";
import type { HelpMediaEntry, HelpTopicId } from "../types/help.types";

/** `HTMLMediaElement.HAVE_METADATA` — safe threshold for direct `currentTime` assignment. */
const HAVE_METADATA = 1;

export interface HelpPlaybackController {
  videoRef: RefObject<HTMLVideoElement | null>;
  activeStep: string | null;
  mediaFailed: boolean;
  selectStep: (stepId: string) => void;
  onPlay: () => void;
  onPause: () => void;
  onTimeUpdate: () => void;
  onSeeked: () => void;
  onEnded: () => void;
  onLoadedMetadata: () => void;
  onError: () => void;
}

/**
 * Coordinates `<video>` playback with help steps: highlights the active step during playback,
 * seeks and plays on step selection (handling `preload="none"` pending metadata), preserves step
 * position across locale/theme source swaps, and resets when navigating to another topic.
 */
export function useHelpPlayback(
  topic: HelpTopicId,
  entry: HelpMediaEntry | null,
): HelpPlaybackController {
  const src = entry?.src;
  const chapters = entry?.kind === "video" ? entry.chapters : undefined;

  const [shown, setShown] = useState({ topic, src });
  const [activeStep, setActiveStep] = useState<string | null>(null);
  const [mediaFailed, setMediaFailed] = useState(false);

  if (shown.topic !== topic || shown.src !== src) {
    setShown({ topic, src });
    setMediaFailed(false);
    // A new topic, or no recording for this locale and theme: there is no step to keep.
    if (shown.topic !== topic || !src) setActiveStep(null);
  }

  const videoRef = useRef<HTMLVideoElement | null>(null);
  const appliedRef = useRef({ topic, src });
  const hasStartedRef = useRef(false);
  // The user's wish to play. `video.paused` cannot tell: a new `src` pauses the element.
  const isPlayingRef = useRef(false);
  /** Position to apply once the metadata of a (re)loading source arrives. */
  const pendingSeekRef = useRef<number | null>(null);
  const playRequestIdRef = useRef(0);

  // A `play()` issued right after `load()` stays pending by itself; a rejection means playback
  // did not start (autoplay policy, or a pause before the metadata, which must win).
  const playVideo = useCallback((video: HTMLVideoElement) => {
    const requestId = ++playRequestIdRef.current;
    video.play()?.catch(() => {
      if (playRequestIdRef.current === requestId) isPlayingRef.current = false;
    });
  }, []);

  // A layout effect: the reloading element reports `timeupdate` at 0 before a passive effect of a
  // transition would run, which would overwrite the step to resume from.
  useLayoutEffect(() => {
    const applied = appliedRef.current;
    if (applied.topic === topic && applied.src === entry?.src) return;
    appliedRef.current = { topic, src: entry?.src };

    if (applied.topic !== topic || entry?.kind !== "video") {
      hasStartedRef.current = false;
      isPlayingRef.current = false;
      pendingSeekRef.current = null;
      return;
    }

    // Video has not started yet: React already swapped `poster` and `src`.
    const video = videoRef.current;
    if (!hasStartedRef.current || !video) return;

    const chapter = entry.chapters?.find((item) => item.step === activeStep);
    pendingSeekRef.current = chapter ? chapter.startMs / 1000 : 0;
    video.load();
    if (isPlayingRef.current) playVideo(video);
  }, [topic, entry, activeStep, playVideo]);

  const syncFromVideo = useCallback(() => {
    const video = videoRef.current;
    if (!video || !chapters || pendingSeekRef.current !== null) return;
    hasStartedRef.current = true;
    // Chromium truncates `currentTime` to microseconds, so an exact seek reads slightly low.
    const currentMs = Math.round(video.currentTime * 1000);
    const lastStep = chapters[chapters.length - 1]?.step ?? null;
    setActiveStep(video.ended ? lastStep : stepAt(chapters, currentMs));
  }, [chapters]);

  const onPlay = useCallback(() => {
    hasStartedRef.current = true;
    isPlayingRef.current = true;
    syncFromVideo();
  }, [syncFromVideo]);

  const onPause = useCallback(() => {
    isPlayingRef.current = false;
  }, []);

  const onEnded = useCallback(() => {
    hasStartedRef.current = true;
    isPlayingRef.current = false;
    if (!chapters || chapters.length === 0) return;
    setActiveStep(chapters[chapters.length - 1].step);
  }, [chapters]);

  const onLoadedMetadata = useCallback(() => {
    const video = videoRef.current;
    const timeSec = pendingSeekRef.current;
    if (!video || timeSec === null) return;
    pendingSeekRef.current = null;
    video.currentTime = timeSec;
  }, []);

  const onError = useCallback(() => {
    hasStartedRef.current = false;
    isPlayingRef.current = false;
    pendingSeekRef.current = null;
    setMediaFailed(true);
    setActiveStep(null);
  }, []);

  const selectStep = useCallback(
    (stepId: string) => {
      const chapter = chapters?.find((item) => item.step === stepId);
      const video = videoRef.current;
      if (!chapter || !video) return;

      const targetSec = chapter.startMs / 1000;
      hasStartedRef.current = true;
      isPlayingRef.current = true;
      setActiveStep(stepId);

      if (video.readyState >= HAVE_METADATA) {
        pendingSeekRef.current = null;
        video.currentTime = targetSec;
      } else {
        pendingSeekRef.current = targetSec;
        video.load();
      }
      playVideo(video);
    },
    [chapters, playVideo],
  );

  return {
    videoRef,
    activeStep,
    mediaFailed,
    selectStep,
    onPlay,
    onPause,
    onTimeUpdate: syncFromVideo,
    onSeeked: syncFromVideo,
    onEnded,
    onLoadedMetadata,
    onError,
  };
}
