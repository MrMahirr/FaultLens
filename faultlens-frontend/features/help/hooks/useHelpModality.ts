"use client";

import { useState, useSyncExternalStore } from "react";
import { subscribeLayers, trackNewLayers } from "@/shared/lib/layers";

/**
 * Whether the help panel runs modal. A docked panel beside a dialog that opened after it must not
 * turn modal if the viewport shrinks below desktop width (taking the dialog's focus and covering
 * it); it stays non-modal behind the dialog until that dialog closes, then turns modal.
 */
export function useHelpModality(requested: boolean): boolean {
  const [hasNewLayer] = useState(trackNewLayers);
  const covered = useSyncExternalStore(subscribeLayers, hasNewLayer, () => false);
  const [modal, setModal] = useState(requested);

  // Once modal the panel is itself a new layer, so `covered` only counts while it is not.
  const next = requested && (modal || !covered);
  if (next !== modal) setModal(next);
  return next;
}
