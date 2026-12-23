import { afterEach, describe, expect, it, vi } from "vitest";
import { THEMES, type ThemeId } from "@/shared/lib/theme";
import type {
  HelpMediaChapter,
  HelpMediaEntry,
  HelpMediaManifest,
  HelpTopicId,
} from "../types/help.types";
import { formatMediaTime, helpMedia, stepAt } from "./media";

const mockManifest = vi.hoisted(() => ({}) as HelpMediaManifest);

vi.mock("./media.manifest.json", () => ({
  default: mockManifest,
}));

function makeEntry(locale: "tr" | "en", theme: ThemeId): HelpMediaEntry {
  return {
    kind: "video",
    src: `/help/alarm-rule.${locale}.${theme}.mp4?v=0123456789`,
    poster: `/help/alarm-rule.${locale}.${theme}.webp?v=0123456789`,
    width: 960,
    height: 600,
    durationMs: 38_000,
    chapters: [
      { step: "open", startMs: 0 },
      { step: "type", startMs: 7_000 },
      { step: "condition", startMs: 15_000 },
    ],
  };
}

describe("stepAt", () => {
  const chapters: HelpMediaChapter[] = [
    { step: "open", startMs: 0 },
    { step: "type", startMs: 7_000 },
    { step: "condition", startMs: 15_000 },
  ];

  it("returns null for undefined or empty chapters", () => {
    expect(stepAt(undefined, 0)).toBeNull();
    expect(stepAt([], 5_000)).toBeNull();
  });

  it("handles boundary timestamps: 0, exact chapter starts, and after the last chapter", () => {
    expect(stepAt(chapters, 0)).toBe("open");
    expect(stepAt(chapters, 6_999)).toBe("open");
    expect(stepAt(chapters, 7_000)).toBe("type");
    expect(stepAt(chapters, 14_999)).toBe("type");
    expect(stepAt(chapters, 15_000)).toBe("condition");
    expect(stepAt(chapters, 99_000)).toBe("condition");
  });

  it("returns null before the first chapter and for NaN timestamps", () => {
    const delayed: HelpMediaChapter[] = [
      { step: "open", startMs: 2_000 },
      { step: "type", startMs: 8_000 },
    ];
    expect(stepAt(delayed, 0)).toBeNull();
    expect(stepAt(delayed, 1_999)).toBeNull();
    expect(stepAt(delayed, 2_000)).toBe("open");
    expect(stepAt(chapters, -1)).toBeNull();
    expect(stepAt(chapters, Number.NaN)).toBeNull();
  });

  it("returns the last matching chapter when timestamps tie", () => {
    const tied: HelpMediaChapter[] = [
      { step: "open", startMs: 0 },
      { step: "type", startMs: 0 },
    ];
    expect(stepAt(tied, 0)).toBe("type");
  });
});

describe("formatMediaTime", () => {
  it("formats milliseconds as m:ss", () => {
    expect(formatMediaTime(0)).toBe("0:00");
    expect(formatMediaTime(7_000)).toBe("0:07");
    expect(formatMediaTime(38_000)).toBe("0:38");
    expect(formatMediaTime(65_900)).toBe("1:05");
    expect(formatMediaTime(-500)).toBe("0:00");
    expect(formatMediaTime(Number.NaN)).toBe("0:00");
  });
});

describe("helpMedia", () => {
  afterEach(() => {
    for (const key of Object.keys(mockManifest) as HelpTopicId[]) {
      delete mockManifest[key];
    }
  });

  it("returns null when topic, locale, or theme is missing", () => {
    expect(helpMedia("alarm-rule", "tr", "sahil")).toBeNull();

    mockManifest["alarm-rule"] = { tr: {} };
    expect(helpMedia("alarm-rule", "tr", "sahil")).toBeNull();
    expect(helpMedia("alarm-rule", "en", "sahil")).toBeNull();
  });

  it("returns each theme's own entry for every theme in THEMES", () => {
    const trByTheme: Partial<Record<ThemeId, HelpMediaEntry>> = {};
    const enByTheme: Partial<Record<ThemeId, HelpMediaEntry>> = {};
    for (const theme of THEMES) {
      trByTheme[theme] = makeEntry("tr", theme);
      enByTheme[theme] = makeEntry("en", theme);
    }
    mockManifest["alarm-rule"] = { tr: trByTheme, en: enByTheme };

    for (const theme of THEMES) {
      const trEntry = helpMedia("alarm-rule", "tr", theme);
      expect(trEntry).toEqual(trByTheme[theme]);
      expect(trEntry?.src).toContain(`.tr.${theme}.mp4`);

      const enEntry = helpMedia("alarm-rule", "en", theme);
      expect(enEntry).toEqual(enByTheme[theme]);
      expect(enEntry?.src).toContain(`.en.${theme}.mp4`);
    }
  });
});
