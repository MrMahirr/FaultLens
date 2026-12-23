"use client";

import { useState, useSyncExternalStore } from "react";
import { subscribeLayers, trackNewLayers } from "@/shared/lib/layers";

/**
 * Whether the help panel runs modal. A non-modal panel lying under a dialog that was opened after
 * it must not turn modal (the viewport shrank), or it would jump above that dialog and take its
 * focus; it turns modal once the dialog is gone.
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
