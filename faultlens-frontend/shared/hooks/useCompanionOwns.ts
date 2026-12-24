"use client";

import { useCallback, useSyncExternalStore } from "react";
import { getCompanion, subscribeCompanion } from "@/shared/lib/companion";
import { subscribeLayers } from "@/shared/lib/layers";

function subscribe(onChange: () => void): () => void {
  const unsubCompanion = subscribeCompanion(onChange);
  const unsubLayers = subscribeLayers(onChange);
  return () => {
    unsubCompanion();
    unsubLayers();
  };
}

const getServerSnapshot = (): string | undefined => undefined;

/**
 * Returns the registered companion element's id while this modal layer is topmost,
 * for wiring `aria-owns` on open dialogs and drawers.
 */
export function useCompanionOwns(isTop: () => boolean): string | undefined {
  const getSnapshot = useCallback(() => {
    if (!isTop()) return undefined;
    return getCompanion()?.id || undefined;
  }, [isTop]);

  return useSyncExternalStore(subscribe, getSnapshot, getServerSnapshot);
}
