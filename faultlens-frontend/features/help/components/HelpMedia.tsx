"use client";

import { useState, type RefObject } from "react";
import { VideoOff } from "lucide-react";
import { useTranslations } from "next-intl";
import { cn } from "@/shared/lib/utils";
import { formatMediaTime } from "../lib/media";
import type { HelpMediaEntry } from "../types/help.types";

export interface HelpMediaProps {
  entry: HelpMediaEntry | null;
  title: string;
  summary: string;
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
 * ratio up front to avoid layout shift, never autoplays, and replaces a broken video with a notice.
 */
export function HelpMedia({
  entry,
  title,
  summary,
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
  const src = entry?.src ?? null;
  const [prevSrc, setPrevSrc] = useState<string | null>(src);
  const [failed, setFailed] = useState(false);

  if (src !== prevSrc) {
    setPrevSrc(src);
    setFailed(false);
  }

  if (!entry) return null;

  const aspectRatio = `${entry.width} / ${entry.height}`;

  if (entry.kind === "image") {
    const alt = summary ? `${title} — ${summary}` : title;
    return (
      <div
        className="overflow-hidden rounded-[var(--r-md)] border border-border-strong bg-bg-secondary"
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
        />
      </div>
    );
  }

  if (failed) {
    return (
      <div className="banner c-warn" role="status">
        <VideoOff size={15} aria-hidden="true" />
        <p className="small">{t("videoFailed")}</p>
      </div>
    );
  }

  const handleError = () => {
    setFailed(true);
    onError?.();
  };

  return (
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
        onPlay={onPlay}
        onPause={onPause}
        onTimeUpdate={onTimeUpdate}
        onSeeked={onSeeked}
        onEnded={onEnded}
        onLoadedMetadata={onLoadedMetadata}
        onError={handleError}
      />
      {entry.durationMs !== undefined && (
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
  );
}
