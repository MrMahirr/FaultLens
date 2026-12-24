/**
 * The FaultLens mark: an F cut by a geological fault, its lower part slipped. The only source of
 * its geometry, used by BrandMark and by `pnpm brand:build` for the static icons. 24x24 box; the
 * straight edges sit on 1.5 steps so they land on whole pixels at 16px.
 */
export const BRAND_MARK_UPPER = "M4.5 3h15.75l-3 4.5H9v3l-4.5 2.7z";
export const BRAND_MARK_LOWER = "M6 15l5-3h6.25l-3 4.5H10.5V21H6z";

/** Icon colours, from the default theme (sahil): --primary-bg, --primary-fg and --signal. */
export const BRAND_ICON_COLORS = { tile: "#015e9d", upper: "#ffffff", lower: "#fcd679" };

/**
 * The mark on a solid tile, readable on light and dark browser chrome alike. `padding` widens the
 * view box around the 24x24 mark; `radius` rounds the tile (0 for an opaque square).
 */
export function brandIconSvg({ padding = 0, radius = 5 } = {}): string {
  const { tile, upper, lower } = BRAND_ICON_COLORS;
  const size = 24 + padding * 2;
  const box = `${-padding} ${-padding} ${size} ${size}`;
  return `<svg xmlns="http://www.w3.org/2000/svg" viewBox="${box}">
  <rect x="${-padding}" y="${-padding}" width="${size}" height="${size}" rx="${radius}" fill="${tile}"/>
  <path d="${BRAND_MARK_UPPER}" fill="${upper}"/>
  <path d="${BRAND_MARK_LOWER}" fill="${lower}"/>
</svg>
`;
}
