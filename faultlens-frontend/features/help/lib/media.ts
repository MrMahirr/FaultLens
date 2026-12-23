import type { Locale } from "@/i18n/config";
import type { ThemeId } from "@/shared/lib/theme";
import type {
  HelpMediaChapter,
  HelpMediaEntry,
  HelpMediaManifest,
  HelpTopicId,
} from "../types/help.types";
import rawManifest from "./media.manifest.json";

/**
 * Returns the manifest entry for a topic, locale, and theme, or `null` when missing.
 * Performs no runtime validation; the build script owns manifest integrity.
 */
export function helpMedia(
  topic: HelpTopicId,
  locale: Locale,
  theme: ThemeId,
): HelpMediaEntry | null {
  const manifest = rawManifest as HelpMediaManifest;
  return manifest[topic]?.[locale]?.[theme] ?? null;
}

/**
 * Returns the step id of the last chapter whose `startMs <= currentMs`,
 * or `null` when chapters are absent/empty or playback is before the first chapter.
 */
export function stepAt(
  chapters: readonly HelpMediaChapter[] | undefined,
  currentMs: number,
): string | null {
  if (!chapters || chapters.length === 0 || Number.isNaN(currentMs)) return null;

  let active: string | null = null;
  for (const chapter of chapters) {
    if (chapter.startMs <= currentMs) {
      active = chapter.step;
    }
  }
  return active;
}

/** Formats a millisecond offset or duration as `m:ss` (e.g. `0:07`, `1:05`). */
export function formatMediaTime(ms: number): string {
  if (!Number.isFinite(ms) || ms <= 0) return "0:00";
  const totalSeconds = Math.floor(ms / 1000);
  const minutes = Math.floor(totalSeconds / 60);
  const seconds = totalSeconds % 60;
  return `${minutes}:${String(seconds).padStart(2, "0")}`;
}
