"use client";

import {
  useId,
  useLayoutEffect,
  useRef,
  useState,
  type RefObject,
  type SyntheticEvent,
} from "react";
import { VideoOff } from "lucide-react";
import { useTranslations } from "next-intl";
import { cn } from "@/shared/lib/utils";
import { formatMediaTime } from "../lib/media";
import type { HelpMediaEntry } from "../types/help.types";

export interface HelpMediaProps {
  entry: HelpMediaEntry | null;
  title: string;
  summary: string;
  /** The media could not be loaded; owned by the caller, which hears of it through `onError`. */
  failed?: boolean;
  videoRef?: RefObject<HTMLVideoElement | null>;
  onPlay?: () => void;
  onPause?: () => void;
  onTimeUpdate?: () => void;
  onSeeked?: () => void;
  onEnded?: () => void;
  onLoadedMetadata?: () => void;
  onError?: () => void;
}

/**
 * Renders the video walkthrough or annotated image for a help topic. Reserves the frame aspect
 * ratio up front to avoid layout shift, never autoplays, and replaces broken media with a notice.
 */
export function HelpMedia({
  entry,
  title,
  summary,
  failed = false,
  videoRef,
  onPlay,
  onPause,
  onTimeUpdate,
  onSeeked,
  onEnded,
  onLoadedMetadata,
  onError,
}: HelpMediaProps) {
  const t = useTranslations("help.ui");
  const openImageId = useId();
  const [hasPlayed, setHasPlayed] = useState(false);
  const noticeRef = useRef<HTMLDivElement>(null);
  const refocusRef = useRef(false);

  // The removed media had focus: hand it to the notice that took its place.
  useLayoutEffect(() => {
    if (!failed || !refocusRef.current) return;
    refocusRef.current = false;
    noticeRef.current?.focus({ preventScroll: true });
  }, [failed]);

  if (!entry) return null;

  const aspectRatio = `${entry.width} / ${entry.height}`;

  const handlePlay = () => {
    setHasPlayed(true);
    onPlay?.();
  };

  const handleVideoError = (event: SyntheticEvent<HTMLVideoElement>) => {
    refocusRef.current = document.activeElement === event.currentTarget;
    setHasPlayed(false);
    onError?.();
  };

  const handleImageError = (event: SyntheticEvent<HTMLImageElement>) => {
    const link = event.currentTarget.parentElement;
    refocusRef.current =
      document.activeElement === event.currentTarget || document.activeElement === link;
    onError?.();
  };

  const alt = summary ? `${title} — ${summary}` : title;

  return (
    <>
      {/* Mounted before any failure so the notice is announced; out of the flow while empty. */}
      <div role="status" className={failed ? undefined : "sr-only"}>
        {failed && (
          <div ref={noticeRef} tabIndex={-1} className="banner c-warn">
            <VideoOff size={15} aria-hidden="true" />
            <p className="small">{t("videoFailed")}</p>
          </div>
        )}
      </div>
      {!failed && entry.kind === "image" && (
        <>
          <a
            href={entry.src}
            target="_blank"
            rel="noopener"
            aria-describedby={openImageId}
            className="block overflow-hidden rounded-[var(--r-md)] border border-border-strong bg-bg-secondary"
            style={{ aspectRatio }}
          >
            {/* eslint-disable-next-line @next/next/no-img-element -- sized local webp */}
            <img
              src={entry.src}
              width={entry.width}
              height={entry.height}
              alt={alt}
              style={{ aspectRatio }}
              className="block h-full w-full object-contain"
              onError={handleImageError}
            />
          </a>
          {/* Keeps alt as the link's accessible name while describing the full-size action. */}
          <span id={openImageId} className="sr-only" aria-hidden="true">
            {t("openImage")}
          </span>
        </>
      )}
      {!failed && entry.kind === "video" && (
        <div
          className="relative overflow-hidden rounded-[var(--r-md)] border border-border-strong bg-bg-secondary"
          style={{ aspectRatio }}
        >
          <video
            ref={videoRef}
            src={entry.src}
            poster={entry.poster}
            width={entry.width}
            height={entry.height}
            controls
            muted
            playsInline
            preload="none"
            aria-label={title}
            style={{ aspectRatio }}
            className="block h-full w-full"
            onPlay={handlePlay}
            onPause={onPause}
            onTimeUpdate={onTimeUpdate}
            onSeeked={onSeeked}
            onEnded={onEnded}
            onLoadedMetadata={onLoadedMetadata}
            onError={handleVideoError}
          />
          {!hasPlayed && entry.durationMs !== undefined && (
            <span
              className={cn(
                "pointer-events-none absolute right-2 top-2 rounded-[var(--r-xs)] border border-border-strong bg-bg-raised",
                "px-1.5 py-0.5 mono text-xs leading-none tabular-nums text-text-secondary",
              )}
            >
              {formatMediaTime(entry.durationMs)}
            </span>
          )}
        </div>
      )}
    </>
  );
}
