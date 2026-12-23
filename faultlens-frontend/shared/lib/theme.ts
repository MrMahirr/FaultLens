/**
 * Independent named themes shared by the pre-paint bootstrap script, the UI store, and React.
 */

export const THEMES = [
  "beyaz",
  "siyah",
  "sahil",
  "yaban-mersini",
  "pamuk-seker",
  "gece-denizi",
  "limonata",
  "orman",
  "fistik",
  "visne",
] as const;

export type ThemeId = (typeof THEMES)[number];
export const DEFAULT_THEME: ThemeId = "sahil";
export type MotionPreference = "on" | "off";

/** localStorage key of the persisted UI store (zustand `persist`). */
export const UI_STORE_KEY = "faultlens-ui";

const THEME_SET: ReadonlySet<string> = new Set(THEMES);

const LEGACY_THEME_MAP: Readonly<Record<string, ThemeId>> = {
  light: "beyaz",
  dark: "siyah",
};

/**
 * Maps any stored/unknown theme value to a valid ThemeId
 * (legacy "light" → "beyaz", "dark" → "siyah"; "system" and unknown → DEFAULT_THEME).
 */
export function normalizeTheme(value: unknown): ThemeId {
  if (typeof value === "string") {
    if (THEME_SET.has(value)) return value as ThemeId;
    if (Object.hasOwn(LEGACY_THEME_MAP, value)) return LEGACY_THEME_MAP[value];
  }
  return DEFAULT_THEME;
}

/**
 * Runs synchronously in <head> before hydration so the first paint already has the right
 * theme and motion setting (no flash). Mirrors normalizeTheme; kept dependency-free on purpose.
 */
export const THEME_BOOTSTRAP_SCRIPT = `(function(){var d=document.documentElement;var def=${JSON.stringify(
  DEFAULT_THEME,
)};var list=${JSON.stringify(THEMES)};var legacy=${JSON.stringify(
  LEGACY_THEME_MAP,
)};var t=def;var m="on";try{var s=(JSON.parse(localStorage.getItem(${JSON.stringify(
  UI_STORE_KEY,
)})||"{}")||{}).state||{};var p=s.theme;t=typeof p==="string"?list.indexOf(p)!==-1?p:Object.prototype.hasOwnProperty.call(legacy,p)?legacy[p]:def:def;m=s.motion==="off"?"off":"on";}catch(e){}d.setAttribute("data-theme",t);d.setAttribute("data-motion",m);})();`;
