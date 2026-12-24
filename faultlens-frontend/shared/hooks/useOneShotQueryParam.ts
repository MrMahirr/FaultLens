"use client";

import { useEffect, useState } from "react";

interface OneShotQueryParamOptions {
  /** Query params added when missing while the one-shot parameter is scrubbed (e.g. `tab`). */
  ensure?: Record<string, string>;
}

function readQueryParam(name: string): string | null {
  if (typeof window === "undefined") return null;
  return new URLSearchParams(window.location.search).get(name);
}

/**
 * A query parameter that carries a one-time message (`?notice=...`, `?linked=google`): its value
 * is read once, on the first client render, and the parameter is removed from the address bar
 * right away so a reload or a shared link does not repeat the message.
 *
 * The value is the raw string (null when absent); callers accept only the values they know.
 * Render the notice only after hydration (`useIsClient`), because the server never sees it.
 */
export function useOneShotQueryParam(
  name: string,
  { ensure }: OneShotQueryParamOptions = {},
): string | null {
  const [value] = useState<string | null>(() => readQueryParam(name));
  // Content-keyed so a fresh `ensure` object per render does not re-run the effect.
  const ensureKey = ensure ? JSON.stringify(ensure) : "";

  useEffect(() => {
    if (value === null) return;
    const params = new URLSearchParams(window.location.search);
    if (!params.has(name)) return;
    params.delete(name);
    const defaults: Record<string, string> = ensureKey ? JSON.parse(ensureKey) : {};
    for (const [key, fallback] of Object.entries(defaults)) {
      if (!params.get(key)) params.set(key, fallback);
    }
    const search = params.toString();
    window.history.replaceState(
      null,
      "",
      `${window.location.pathname}${search ? `?${search}` : ""}${window.location.hash}`,
    );
  }, [name, value, ensureKey]);

  return value;
}
