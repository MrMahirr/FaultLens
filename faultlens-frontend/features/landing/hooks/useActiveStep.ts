"use client";

import { useCallback, useEffect, useRef, useState } from "react";

/**
 * Tracks which step element is closest to the vertical middle of the viewport.
 * Falls back cleanly to step 0 when IntersectionObserver is unavailable (SSR, jsdom).
 */
export function useActiveStep(stepCount: number) {
  const [activeIndex, setActiveIndex] = useState(0);
  const nodesRef = useRef<(HTMLElement | null)[]>([]);

  const registerStep = useCallback((index: number, node: HTMLElement | null) => {
    nodesRef.current[index] = node;
  }, []);

  useEffect(() => {
    if (typeof IntersectionObserver === "undefined" || stepCount <= 0) return;

    const indexByNode = new Map<Element, number>();
    const intersecting = new Set<number>();

    const observer = new IntersectionObserver(
      (entries) => {
        for (const entry of entries) {
          const idx = indexByNode.get(entry.target);
          if (idx === undefined) continue;
          if (entry.isIntersecting) {
            intersecting.add(idx);
          } else {
            intersecting.delete(idx);
          }
        }

        if (intersecting.size === 0) return;

        // Pick the intersecting step whose vertical center is closest to the viewport middle.
        const midY = window.innerHeight / 2;
        let bestIdx = -1;
        let bestDist = Infinity;

        for (const idx of intersecting) {
          const el = nodesRef.current[idx];
          if (!el) continue;
          const rect = el.getBoundingClientRect();
          const dist = Math.abs(rect.top + rect.height / 2 - midY);
          if (dist < bestDist) {
            bestDist = dist;
            bestIdx = idx;
          }
        }

        if (bestIdx >= 0) {
          setActiveIndex(bestIdx);
        }
      },
      // Narrow band around the viewport middle so the active step switches as it passes center.
      { rootMargin: "-40% 0px -40% 0px", threshold: 0 },
    );

    for (let i = 0; i < stepCount; i += 1) {
      const node = nodesRef.current[i];
      if (node) {
        indexByNode.set(node, i);
        observer.observe(node);
      }
    }

    return () => observer.disconnect();
  }, [stepCount]);

  return { activeIndex, registerStep };
}
