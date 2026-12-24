import { BRAND_MARK_LOWER, BRAND_MARK_UPPER } from "@/shared/lib/brand";

/** FaultLens mark: an F cut by a fault, its slipped lower part in the signal colour. Decorative;
 * the product name next to it carries the meaning. Used by the sidebar, identity pages and
 * landing. */
export function BrandMark({ size = 22 }: { size?: number }) {
  return (
    <svg width={size} height={size} viewBox="0 0 24 24" aria-hidden="true">
      <path d={BRAND_MARK_UPPER} fill="currentColor" />
      <path d={BRAND_MARK_LOWER} fill="var(--signal-ink)" />
    </svg>
  );
}
