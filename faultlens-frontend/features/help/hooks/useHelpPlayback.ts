"use client";

import { useCallback, useEffect, useRef, useState, type RefObject } from "react";
import { stepAt } from "../lib/media";
import type { HelpMediaEntry, HelpTopicId } from "../types/help.types";

/** `HTMLMediaElement.HAVE_METADATA` — safe threshold for direct `currentTime` assignment. */
const HAVE_METADATA = 1;

interface PendingSeek {
  timeSec: number;
  shouldPlay: boolean;
  playCalled: boolean;
}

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

  const [prevTopic, setPrevTopic] = useState(topic);
  const [prevSrc, setPrevSrc] = useState(src);
  const [activeStep, setActiveStep] = useState<string | null>(null);
  const [mediaFailed, setMediaFailed] = useState(false);

  if (topic !== prevTopic) {
    setPrevTopic(topic);
    setPrevSrc(src);
    setActiveStep(null);
    setMediaFailed(false);
  } else if (src !== prevSrc) {
    setPrevSrc(src);
    setMediaFailed(false);
  }

  const videoRef = useRef<HTMLVideoElement | null>(null);
  const prevTopicRef = useRef(topic);
  const prevSrcRef = useRef(src);
  const activeStepRef = useRef<string | null>(null);
  const hasStartedRef = useRef(false);
  const isPlayingRef = useRef(false);
  const pendingSeekRef = useRef<PendingSeek | null>(null);
  const playRequestIdRef = useRef(0);

  const playVideo = useCallback((video: HTMLVideoElement, requestId: number) => {
    const result = video.play();
    if (result && typeof result.catch === "function") {
      result.catch((error: unknown) => {
        if (playRequestIdRef.current !== requestId) return;
        const name =
          typeof error === "object" && error !== null && "name" in error
            ? String((error as { name: unknown }).name)
            : "";
        if (name === "AbortError" && pendingSeekRef.current?.shouldPlay) {
          // Load interrupted this play attempt; retry once metadata arrives.
          pendingSeekRef.current.playCalled = false;
          return;
        }
        isPlayingRef.current = false;
      });
    }
  }, []);

  useEffect(() => {
    if (topic !== prevTopicRef.current) {
      prevTopicRef.current = topic;
      prevSrcRef.current = entry?.src;
      activeStepRef.current = null;
      hasStartedRef.current = false;
      isPlayingRef.current = false;
      pendingSeekRef.current = null;
      playRequestIdRef.current += 1;
      return;
    }

    if (entry?.src === prevSrcRef.current) return;
    prevSrcRef.current = entry?.src;

    if (!entry || entry.kind !== "video") {
      hasStartedRef.current = false;
      isPlayingRef.current = false;
      pendingSeekRef.current = null;
      return;
    }

    // Video has not started yet: React already swapped `poster` and `src`.
    if (!hasStartedRef.current) return;

    const video = videoRef.current;
    if (!video) return;

    const wasPlaying = isPlayingRef.current || !video.paused;
    const currentStep = activeStepRef.current;
    const targetChapter = currentStep
      ? entry.chapters?.find((chapter) => chapter.step === currentStep)
      : undefined;
    const targetSec = targetChapter ? targetChapter.startMs / 1000 : 0;

    playRequestIdRef.current += 1;
    const requestId = playRequestIdRef.current;
    isPlayingRef.current = wasPlaying;

    video.load();
    if (video.readyState >= HAVE_METADATA) {
      pendingSeekRef.current = null;
      video.currentTime = targetSec;
      if (wasPlaying) {
        playVideo(video, requestId);
      }
    } else {
      pendingSeekRef.current = {
        timeSec: targetSec,
        shouldPlay: wasPlaying,
        playCalled: wasPlaying,
      };
      if (wasPlaying) {
        playVideo(video, requestId);
      }
    }
  }, [topic, entry, playVideo]);

  const syncFromVideo = useCallback(() => {
    const video = videoRef.current;
    if (!video || !chapters || pendingSeekRef.current) return;
    hasStartedRef.current = true;
    if (video.ended) {
      const last = chapters.length > 0 ? chapters[chapters.length - 1].step : null;
      activeStepRef.current = last;
      setActiveStep(last);
      return;
    }
    const next = stepAt(chapters, video.currentTime * 1000);
    activeStepRef.current = next;
    setActiveStep(next);
  }, [chapters]);

  const onPlay = useCallback(() => {
    hasStartedRef.current = true;
    isPlayingRef.current = true;
    const video = videoRef.current;
    if (!video || !chapters || pendingSeekRef.current) return;
    const next = stepAt(chapters, video.currentTime * 1000);
    activeStepRef.current = next;
    setActiveStep(next);
  }, [chapters]);

  const onPause = useCallback(() => {
    isPlayingRef.current = false;
  }, []);

  const onEnded = useCallback(() => {
    hasStartedRef.current = true;
    isPlayingRef.current = false;
    if (!chapters || chapters.length === 0) return;
    const last = chapters[chapters.length - 1].step;
    activeStepRef.current = last;
    setActiveStep(last);
  }, [chapters]);

  const onLoadedMetadata = useCallback(() => {
    const video = videoRef.current;
    const pending = pendingSeekRef.current;
    if (!video || !pending) return;
    pendingSeekRef.current = null;
    video.currentTime = pending.timeSec;
    if (pending.shouldPlay && !pending.playCalled) {
      isPlayingRef.current = true;
      playRequestIdRef.current += 1;
      playVideo(video, playRequestIdRef.current);
    }
  }, [playVideo]);

  const onError = useCallback(() => {
    hasStartedRef.current = false;
    isPlayingRef.current = false;
    pendingSeekRef.current = null;
    activeStepRef.current = null;
    setMediaFailed(true);
    setActiveStep(null);
  }, []);

  const selectStep = useCallback(
    (stepId: string) => {
      if (mediaFailed || !chapters) return;
      const chapter = chapters.find((item) => item.step === stepId);
      const video = videoRef.current;
      if (!chapter || !video) return;

      const targetSec = chapter.startMs / 1000;
      hasStartedRef.current = true;
      isPlayingRef.current = true;
      activeStepRef.current = stepId;
      setActiveStep(stepId);

      playRequestIdRef.current += 1;
      const requestId = playRequestIdRef.current;

      if (video.readyState >= HAVE_METADATA) {
        pendingSeekRef.current = null;
        video.currentTime = targetSec;
        playVideo(video, requestId);
      } else {
        pendingSeekRef.current = {
          timeSec: targetSec,
          shouldPlay: true,
          playCalled: true,
        };
        video.load();
        playVideo(video, requestId);
      }
    },
    [chapters, mediaFailed, playVideo],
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
