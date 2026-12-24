import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import {
  DEFAULT_THEME,
  THEMES,
  THEME_BOOTSTRAP_SCRIPT,
  UI_STORE_KEY,
  normalizeTheme,
} from "./theme";

function runBootstrap() {
  new Function(THEME_BOOTSTRAP_SCRIPT)();
}

describe("normalizeTheme", () => {
  it("keeps every known theme id unchanged", () => {
    for (const id of THEMES) {
      expect(normalizeTheme(id)).toBe(id);
    }
  });

  it("maps legacy light and dark themes to beyaz and siyah", () => {
    expect(normalizeTheme("light")).toBe("beyaz");
    expect(normalizeTheme("dark")).toBe("siyah");
  });

  it("falls back to DEFAULT_THEME for system, unknown and non-string values", () => {
    for (const value of ["system", "", "unknown", undefined, null, 42, {}]) {
      expect(normalizeTheme(value)).toBe(DEFAULT_THEME);
    }
  });
});

describe("THEME_BOOTSTRAP_SCRIPT", () => {
  beforeEach(() => {
    document.documentElement.removeAttribute("data-theme");
    document.documentElement.removeAttribute("data-motion");
  });

  afterEach(() => {
    vi.restoreAllMocks();
  });

  it("applies a stored theme id and motion preference", () => {
    localStorage.setItem(
      UI_STORE_KEY,
      JSON.stringify({ state: { theme: "orman", motion: "off" } }),
    );
    runBootstrap();
    expect(document.documentElement.getAttribute("data-theme")).toBe("orman");
    expect(document.documentElement.getAttribute("data-motion")).toBe("off");
  });

  it("migrates legacy light to beyaz", () => {
    localStorage.setItem(UI_STORE_KEY, JSON.stringify({ state: { theme: "light" } }));
    runBootstrap();
    expect(document.documentElement.getAttribute("data-theme")).toBe("beyaz");
    expect(document.documentElement.getAttribute("data-motion")).toBe("on");
  });

  it("migrates legacy dark to siyah", () => {
    localStorage.setItem(UI_STORE_KEY, JSON.stringify({ state: { theme: "dark" } }));
    runBootstrap();
    expect(document.documentElement.getAttribute("data-theme")).toBe("siyah");
    expect(document.documentElement.getAttribute("data-motion")).toBe("on");
  });

  it("maps legacy system to DEFAULT_THEME", () => {
    localStorage.setItem(UI_STORE_KEY, JSON.stringify({ state: { theme: "system" } }));
    runBootstrap();
    expect(document.documentElement.getAttribute("data-theme")).toBe(DEFAULT_THEME);
  });

  it("falls back to DEFAULT_THEME when stored JSON is broken", () => {
    localStorage.setItem(UI_STORE_KEY, "{broken json");
    runBootstrap();
    expect(document.documentElement.getAttribute("data-theme")).toBe(DEFAULT_THEME);
    expect(document.documentElement.getAttribute("data-motion")).toBe("on");
  });

  it("falls back to DEFAULT_THEME when storage is unreadable", () => {
    vi.spyOn(Storage.prototype, "getItem").mockImplementation(() => {
      throw new Error("storage blocked");
    });
    runBootstrap();
    expect(document.documentElement.getAttribute("data-theme")).toBe(DEFAULT_THEME);
    expect(document.documentElement.getAttribute("data-motion")).toBe("on");
  });
});
