"use client";

import { useMemo } from "react";
import { useFormatter, useNow } from "next-intl";

type DateInput = string | number | Date | null | undefined;

function toDate(value: DateInput): Date | null {
  if (value === null || value === undefined || value === "") return null;
  const d = value instanceof Date ? value : new Date(value);
  return Number.isNaN(d.getTime()) ? null : d;
}

/**
 * Locale-aware date helpers (Intl via next-intl, so tr/en follow the UI language and the
 * configured time zone). Missing or invalid dates render as "—".
 */
export function useDateFormat() {
  const format = useFormatter();
  // Only a re-render trigger (once a minute): its value is the time of the last tick, so using
  // it as the reference made anything newer than that tick read as "in N seconds".
  const tick = useNow({ updateInterval: 60_000 });

  return useMemo(() => {
    const guard = (value: DateInput, fn: (d: Date) => string) => {
      const d = toDate(value);
      return d ? fn(d) : "—";
    };
    return {
      /** 6 Kas 2026 14:03 / 6 Nov 2026, 14:03 */
      dateTime: (value: DateInput) =>
        guard(value, (d) => format.dateTime(d, { dateStyle: "medium", timeStyle: "short" })),
      /** With seconds, for log timestamps. */
      dateTimeLong: (value: DateInput) =>
        guard(value, (d) => format.dateTime(d, { dateStyle: "medium", timeStyle: "medium" })),
      date: (value: DateInput) => guard(value, (d) => format.dateTime(d, { dateStyle: "medium" })),
      /** 14:03:21 */
      time: (value: DateInput) =>
        guard(value, (d) =>
          format.dateTime(d, { hour: "2-digit", minute: "2-digit", second: "2-digit" }),
        ),
      /** "3 dakika önce" / "3 minutes ago" */
      relative: (value: DateInput) =>
        guard(value, (d) => {
          const now = new Date();
          // Client/server clock skew must not produce a future time: clamp to "now".
          return format.relativeTime(d.getTime() > now.getTime() ? now : d, now);
        }),
      number: (value: number) => format.number(value),
    };
    // `tick` renews the helper identity so memoised consumers re-render each minute.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [format, tick]);
}
