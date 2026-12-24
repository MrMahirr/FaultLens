import type { QuotaLimits } from "@/features/platform/api/usePlatformSettings";

export const QUOTA_KINDS = ["personal", "company"] as const;
export type QuotaKind = (typeof QUOTA_KINDS)[number];

export const QUOTA_FIELDS = ["dailyLines", "projects", "members", "sources"] as const;
export type QuotaField = (typeof QUOTA_FIELDS)[number];

export type QuotaStored = Record<QuotaKind, QuotaLimits>;
/** What the inputs hold: text, so half-typed values stay as typed. */
export type QuotaDraft = Record<QuotaKind, Record<QuotaField, string>>;
export type QuotaChanges = Partial<Record<QuotaKind, Partial<QuotaLimits>>>;
export type QuotaFieldError = "required" | "whole" | "min" | "max";

/** The API keeps the counts as int32 and the daily lines as int64 (here: what a number can hold). */
const MAX_COUNT = 2_147_483_647;
const maxOf = (field: QuotaField) => (field === "dailyLines" ? Number.MAX_SAFE_INTEGER : MAX_COUNT);

export function draftOf(stored: QuotaStored): QuotaDraft {
  const one = (limits: QuotaLimits) =>
    Object.fromEntries(QUOTA_FIELDS.map((f) => [f, String(limits[f])])) as Record<
      QuotaField,
      string
    >;
  return { personal: one(stored.personal), company: one(stored.company) };
}

/** A limit is a whole number of at least 1 that the API can store. */
export function quotaFieldError(field: QuotaField, text: string): QuotaFieldError | undefined {
  const value = text.trim();
  if (value === "") return "required";
  if (!/^-?\d+$/.test(value)) return "whole";
  if (Number(value) < 1) return "min";
  return Number(value) > maxOf(field) ? "max" : undefined;
}

export function quotaDraftValid(draft: QuotaDraft): boolean {
  return QUOTA_KINDS.every((kind) =>
    QUOTA_FIELDS.every((field) => quotaFieldError(field, draft[kind][field]) === undefined),
  );
}

/** "020" is the stored 20; text that is no number differs from every stored value. */
const differs = (stored: number, text: string) =>
  text.trim() === "" || Number(text.trim()) !== stored;

/** Only the values that differ from the stored ones; undefined when nothing changed. */
export function quotaChanges(stored: QuotaStored, draft: QuotaDraft): QuotaChanges | undefined {
  const changes: QuotaChanges = {};
  for (const kind of QUOTA_KINDS) {
    for (const field of QUOTA_FIELDS) {
      const text = draft[kind][field];
      if (differs(stored[kind][field], text) && quotaFieldError(field, text) === undefined) {
        changes[kind] = { ...changes[kind], [field]: Number(text) };
      }
    }
  }
  return Object.keys(changes).length > 0 ? changes : undefined;
}

export function quotaDraftDirty(stored: QuotaStored, draft: QuotaDraft): boolean {
  return QUOTA_KINDS.some((kind) =>
    QUOTA_FIELDS.some((field) => differs(stored[kind][field], draft[kind][field])),
  );
}
