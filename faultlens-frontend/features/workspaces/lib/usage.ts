import type { UsageMeter } from "../types/workspace.types";

/** From this share of its limit a meter warns (P11 / 22). */
export const USAGE_WARNING_RATIO = 0.8;

export type UsageLevel = "calm" | "warning" | "full" | "unlimited" | "unknown";

/** Where a counter stands. No limit (or an unlimited workspace) wins over everything; no count is "unknown". */
export function usageLevel(meter: UsageMeter, unlimited: boolean): UsageLevel {
  if (unlimited || meter.limit === null) return "unlimited";
  if (meter.used === null) return "unknown";
  if (meter.used >= meter.limit) return "full";
  if (meter.used >= meter.limit * USAGE_WARNING_RATIO) return "warning";
  return "calm";
}

/** Whole percent of the limit, never above 100: a lowered limit leaves `used` over it. */
export function usagePercent(meter: UsageMeter): number {
  if (meter.used === null || meter.limit === null || meter.limit <= 0) return 0;
  // Multiplied first: 29 / 100 * 100 is 28.999… in floating point.
  return Math.min(100, Math.floor((meter.used * 100) / meter.limit));
}

/** More used than the limit allows (the limit was lowered below what exists). */
export function isOverLimit(meter: UsageMeter): boolean {
  return meter.used !== null && meter.limit !== null && meter.used > meter.limit;
}
