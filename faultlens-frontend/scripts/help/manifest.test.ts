import { format } from "prettier";
import { describe, expect, it } from "vitest";
import {
  MAX_DURATION_MS,
  MAX_VIDEO_BYTES,
  assertStepOrder,
  buildManifest,
  mediaBaseName,
  parseMediaBaseName,
  serializeManifest,
  unreferencedFiles,
  type BuildManifestInput,
  type BuiltVideo,
  type MediaCatalog,
} from "./manifest";

const catalog: MediaCatalog = {
  topics: { "alarm-rule": { steps: ["open", "save"] } },
  locales: ["tr", "en"],
  themes: ["sahil", "siyah"],
};

function video(overrides: Partial<BuiltVideo> = {}): BuiltVideo {
  return {
    topic: "alarm-rule",
    locale: "tr",
    theme: "sahil",
    video: new Uint8Array([1, 2, 3]),
    poster: new Uint8Array([4, 5, 6]),
    width: 960,
    height: 600,
    durationMs: 38_000,
    chapters: [
      { step: "open", startMs: 100 },
      { step: "save", startMs: 9_000 },
    ],
    ...overrides,
  };
}

/** One recording for every locale × theme of the test catalog. */
function fullSet(): BuiltVideo[] {
  return catalog.locales.flatMap((locale) =>
    catalog.themes.map((theme) => video({ locale, theme })),
  );
}

function build(built: BuiltVideo[], options: Partial<Omit<BuildManifestInput, "built">> = {}) {
  return buildManifest({ catalog, built, ...options });
}

function entry(built: BuiltVideo) {
  return build([built, ...fullSet().slice(1)])["alarm-rule"]?.tr?.sahil;
}

describe("manifest entries", () => {
  it("builds a versioned video entry with chapters", () => {
    expect(entry(video())).toEqual({
      kind: "video",
      src: expect.stringMatching(/^\/help\/alarm-rule\.tr\.sahil\.mp4\?v=[0-9a-f]{10}$/),
      poster: expect.stringMatching(/^\/help\/alarm-rule\.tr\.sahil\.webp\?v=[0-9a-f]{10}$/),
      width: 960,
      height: 600,
      durationMs: 38_000,
      chapters: video().chapters,
    });
  });

  it("changes ?v= only for the file whose content changed", () => {
    const before = entry(video());
    const newVideo = entry(video({ video: new Uint8Array([9]) }));
    const newPoster = entry(video({ poster: new Uint8Array([9]) }));

    expect(newVideo?.src).not.toBe(before?.src);
    expect(newVideo?.poster).toBe(before?.poster);
    expect(newPoster?.poster).not.toBe(before?.poster);
    expect(newPoster?.src).toBe(before?.src);
    expect(entry(video())?.src).toBe(before?.src);
  });
});

describe("limits", () => {
  it("accepts a video exactly at the size and length limits", () => {
    const atLimit = video({
      video: new Uint8Array(MAX_VIDEO_BYTES),
      durationMs: MAX_DURATION_MS,
    });
    expect(() => entry(atLimit)).not.toThrow();
  });

  it("rejects a video over 900 KB", () => {
    expect(() => entry(video({ video: new Uint8Array(MAX_VIDEO_BYTES + 1) }))).toThrow(
      /alarm-rule\.tr\.sahil.*900 KB/,
    );
  });

  it("rejects a video over 60 s", () => {
    expect(() => entry(video({ durationMs: MAX_DURATION_MS + 1 }))).toThrow(
      /alarm-rule\.tr\.sahil.*60 s/,
    );
  });
});

describe("completeness", () => {
  it.each([
    ["topic", { topic: "nope" }],
    ["locale", { locale: "de" }],
    ["theme", { theme: "neon" }],
  ])("rejects an unknown %s", (kind, overrides) => {
    expect(() => build([...fullSet(), video(overrides)])).toThrow(new RegExp(`unknown ${kind}`));
  });

  it("rejects a missing locale, also with partial", () => {
    const trOnly = fullSet().filter((item) => item.locale === "tr");
    expect(() => build(trOnly)).toThrow(/missing locale.*alarm-rule en/);
    expect(() => build(trOnly, { partial: true })).toThrow(/missing locale.*alarm-rule en/);
  });

  it("rejects a missing theme unless partial", () => {
    const sahilOnly = fullSet().filter((item) => item.theme === "sahil");
    expect(() => build(sahilOnly)).toThrow(/missing theme.*alarm-rule tr siyah/);
    expect(() => build(sahilOnly, { partial: true })).not.toThrow();
  });

  it("keeps existing entries when only some themes were recorded", () => {
    const existing = build(fullSet());
    const refreshed = build([video({ video: new Uint8Array([9]) })], { existing });

    expect(refreshed["alarm-rule"]?.tr?.siyah).toEqual(existing["alarm-rule"]?.tr?.siyah);
    expect(refreshed["alarm-rule"]?.en).toEqual(existing["alarm-rule"]?.en);
    expect(refreshed["alarm-rule"]?.tr?.sahil?.src).not.toBe(
      existing["alarm-rule"]?.tr?.sahil?.src,
    );
  });

  it("does not mutate the existing manifest", () => {
    const existing = build(fullSet());
    const snapshot = structuredClone(existing);
    build([video({ video: new Uint8Array([9]) })], { existing });
    expect(existing).toEqual(snapshot);
  });

  it("rejects chapters that do not match the topic steps", () => {
    const reordered = video({ chapters: [...video().chapters].reverse() });
    expect(() => entry(reordered)).toThrow(/expected steps open, save/);
  });
});

describe("kept entries", () => {
  /** The topic gained a step after `existing` was built. */
  const changed: MediaCatalog = {
    ...catalog,
    topics: { "alarm-rule": { steps: ["open", "review", "save"] } },
  };
  const retaken = (locale: string) =>
    video({
      locale,
      chapters: [
        { step: "open", startMs: 100 },
        { step: "review", startMs: 4_000 },
        { step: "save", startMs: 9_000 },
      ],
    });
  const existing = () => build(fullSet());

  it("fails a full build when a kept entry no longer matches the topic steps", () => {
    const built = [retaken("tr"), retaken("en")];
    expect(() => build(built, { catalog: changed, existing: existing() })).toThrow(
      /alarm-rule\.(tr|en)\.siyah: expected steps open, review, save/,
    );
  });

  it("drops stale entries with a warning when partial", () => {
    const removed: string[] = [];
    const result = build([retaken("tr"), retaken("en")], {
      catalog: changed,
      existing: existing(),
      partial: true,
      onRemove: (message) => removed.push(message),
    });

    expect(Object.keys(result["alarm-rule"]?.tr ?? {})).toEqual(["sahil"]);
    expect(Object.keys(result["alarm-rule"]?.en ?? {})).toEqual(["sahil"]);
    expect(removed).toHaveLength(2);
    expect(removed.join("\n")).toMatch(/alarm-rule\.tr\.siyah.*expected steps/);
    expect(removed.join("\n")).toMatch(/alarm-rule\.en\.siyah.*expected steps/);
  });

  it("forgets a topic whose entries are all stale", () => {
    const result = build([], { catalog: changed, existing: existing(), partial: true });
    expect(result).toEqual({});
  });

  it.each([
    ["topic", { ...catalog, topics: {} }, 4],
    ["locale", { ...catalog, locales: ["tr"] }, 2],
    ["theme", { ...catalog, themes: ["sahil"] }, 2],
  ])("prunes the entries of a removed %s", (kind, smaller, count) => {
    const removed: string[] = [];
    const result = build([], {
      catalog: smaller,
      existing: existing(),
      onRemove: (message) => removed.push(message),
    });

    expect(removed).toHaveLength(count);
    for (const message of removed) expect(message).toContain(`removed ${kind}`);
    const names = Object.entries(result).flatMap(([topic, byLocale]) =>
      Object.entries(byLocale).flatMap(([locale, byTheme]) =>
        Object.keys(byTheme).map((theme) => `${topic}.${locale}.${theme}`),
      ),
    );
    expect(names).toHaveLength(4 - count);
  });
});

describe("unreferencedFiles", () => {
  const manifest = build(fullSet());
  const referenced = ["alarm-rule.tr.sahil.mp4", "alarm-rule.tr.sahil.webp"];

  it("lists media files that no entry points at", () => {
    const stale = ["alarm-rule.tr.neon.mp4", "old-topic.en.sahil.webp"];
    expect(unreferencedFiles(manifest, [...referenced, ...stale])).toEqual(stale);
  });

  it("never lists files outside the topic.locale.theme pattern", () => {
    const other = [
      "README.md",
      "logo.webp",
      "intro.tr.mp4",
      "alarm-rule.tr.neon.png",
      "alarm-rule.tr.neon.extra.mp4",
      ".alarm-rule.tr.neon.mp4",
    ];
    expect(unreferencedFiles(manifest, other)).toEqual([]);
  });
});

describe("assertStepOrder", () => {
  it("accepts every step exactly once and in order", () => {
    expect(() => assertStepOrder(["a", "b"], ["a", "b"], "x")).not.toThrow();
  });

  it.each([[["a"]], [["b", "a"]], [["a", "a", "b"]], [["a", "b", "c"]]])("rejects %j", (actual) => {
    expect(() => assertStepOrder(["a", "b"], actual, "x")).toThrow(/x: expected steps a, b/);
  });
});

describe("media names", () => {
  it("round-trips topic, locale and theme", () => {
    const id = { topic: "alarm-rule", locale: "tr", theme: "gece-denizi" };
    expect(mediaBaseName(id)).toBe("alarm-rule.tr.gece-denizi");
    expect(parseMediaBaseName("alarm-rule.tr.gece-denizi")).toEqual(id);
  });

  it("rejects other names", () => {
    expect(() => parseMediaBaseName("alarm-rule.tr")).toThrow(/topic\.locale\.theme/);
  });
});

describe("serializeManifest", () => {
  it("is byte-identical for the same input in any order", () => {
    const forward = serializeManifest(build(fullSet()));
    const backward = serializeManifest(build(fullSet().reverse()));

    expect(backward).toBe(forward);
    expect(forward.endsWith("}\n")).toBe(true);
    expect(forward.indexOf('"en"')).toBeLessThan(forward.indexOf('"tr"'));
    expect(forward.indexOf('"chapters"')).toBeLessThan(forward.indexOf('"src"'));
  });

  it("is already Prettier-formatted", async () => {
    for (const manifest of [{}, build(fullSet())]) {
      const text = serializeManifest(manifest);
      expect(await format(text, { parser: "json", printWidth: 100 })).toBe(text);
    }
  });
});
