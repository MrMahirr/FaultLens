/**
 * Pure rules of the help media pipeline (P12 / 6): file names, limits, completeness and the
 * shape of `features/help/lib/media.manifest.json`. No process or file system calls, so both
 * the recorder and the build script share it and it is unit tested.
 */
import { createHash } from "node:crypto";
import type {
  HelpMediaChapter,
  HelpMediaEntry,
  HelpMediaManifest,
} from "../../features/help/types/help.types.ts";

export const MAX_VIDEO_BYTES = 900 * 1024;
export const MAX_DURATION_MS = 60_000;

/** Raw recordings, relative to the frontend root (git-ignored). */
export const RECORDINGS_DIR = "e2e/help/.out";

/** What a manifest may contain; injected so the rules do not depend on the app's modules. */
export interface MediaCatalog {
  topics: Readonly<Record<string, { steps: readonly string[] }>>;
  locales: readonly string[];
  themes: readonly string[];
}

export interface MediaId {
  topic: string;
  locale: string;
  theme: string;
}

/** One encoded recording, ready to become a manifest entry. */
export interface BuiltVideo extends MediaId {
  video: Uint8Array;
  poster: Uint8Array;
  width: number;
  height: number;
  durationMs: number;
  chapters: HelpMediaChapter[];
}

export interface BuildManifestInput {
  catalog: MediaCatalog;
  built: readonly BuiltVideo[];
  /** The manifest on disk; its entries are kept unless `built` replaces them. */
  existing?: object;
  /**
   * Single-theme refreshes: topics may miss themes, and a kept entry that no longer matches the
   * topic's steps is dropped instead of failing the build.
   */
  partial?: boolean;
  /** Told about every existing entry that is not carried over, with the reason. */
  onRemove?: (message: string) => void;
}

type Tree = Record<string, Record<string, Record<string, HelpMediaEntry>>>;

export function mediaBaseName({ topic, locale, theme }: MediaId): string {
  return `${topic}.${locale}.${theme}`;
}

export function parseMediaBaseName(name: string): MediaId {
  const [topic, locale, theme, ...rest] = name.split(".");
  if (!topic || !locale || !theme || rest.length > 0) {
    throw new Error(`"${name}" is not a topic.locale.theme name`);
  }
  return { topic, locale, theme };
}

/** Every step exactly once and in the topic's order. */
export function assertStepOrder(
  expected: readonly string[],
  actual: readonly string[],
  label: string,
): void {
  const matches =
    expected.length === actual.length && expected.every((step, index) => actual[index] === step);
  if (!matches) {
    throw new Error(
      `${label}: expected steps ${expected.join(", ")} but got ${actual.join(", ") || "none"}`,
    );
  }
}

function contentHash(bytes: Uint8Array): string {
  return createHash("sha256").update(bytes).digest("hex").slice(0, 10);
}

function assertKnown(kind: string, value: string, known: readonly string[]): void {
  if (!known.includes(value)) {
    throw new Error(`Help media: unknown ${kind} "${value}"`);
  }
}

function toEntry(item: BuiltVideo, catalog: MediaCatalog): HelpMediaEntry {
  const name = mediaBaseName(item);
  assertKnown("topic", item.topic, Object.keys(catalog.topics));
  assertKnown("locale", item.locale, catalog.locales);
  assertKnown("theme", item.theme, catalog.themes);
  assertStepOrder(
    catalog.topics[item.topic].steps,
    item.chapters.map((chapter) => chapter.step),
    name,
  );
  if (item.video.byteLength > MAX_VIDEO_BYTES) {
    const size = Math.ceil(item.video.byteLength / 1024);
    throw new Error(`${name}: video is ${size} KB, the limit is ${MAX_VIDEO_BYTES / 1024} KB`);
  }
  if (item.durationMs > MAX_DURATION_MS) {
    const seconds = (item.durationMs / 1000).toFixed(1);
    throw new Error(`${name}: video lasts ${seconds} s, the limit is ${MAX_DURATION_MS / 1000} s`);
  }
  return {
    kind: "video",
    src: `/help/${name}.mp4?v=${contentHash(item.video)}`,
    poster: `/help/${name}.webp?v=${contentHash(item.poster)}`,
    width: item.width,
    height: item.height,
    durationMs: item.durationMs,
    chapters: item.chapters,
  };
}

type ManifestItem = MediaId & { entry: HelpMediaEntry };

function flatten(manifest: object): ManifestItem[] {
  return Object.entries(manifest as Tree).flatMap(([topic, byLocale]) =>
    Object.entries(byLocale).flatMap(([locale, byTheme]) =>
      Object.entries(byTheme).map(([theme, entry]) => ({ topic, locale, theme, entry })),
    ),
  );
}

function nest(items: Iterable<ManifestItem>): Tree {
  const tree: Tree = {};
  for (const { topic, locale, theme, entry } of items) {
    const byLocale = (tree[topic] ??= {});
    const byTheme = (byLocale[locale] ??= {});
    byTheme[theme] = entry;
  }
  return tree;
}

/** Which part of an entry's address the catalog no longer has, if any. */
function removedPart({ topic, locale, theme }: MediaId, catalog: MediaCatalog): string | null {
  if (!Object.hasOwn(catalog.topics, topic)) return "topic";
  if (!catalog.locales.includes(locale)) return "locale";
  return catalog.themes.includes(theme) ? null : "theme";
}

/** A video's chapters must still be the topic's steps: an old take may predate a change. */
function assertCurrentSteps(item: ManifestItem, catalog: MediaCatalog): void {
  if (item.entry.kind !== "video") return;
  assertStepOrder(
    catalog.topics[item.topic].steps,
    (item.entry.chapters ?? []).map((chapter) => chapter.step),
    mediaBaseName(item),
  );
}

/** Every listed topic needs every locale and, unless `partial`, every theme. */
function assertComplete(manifest: Tree, catalog: MediaCatalog, partial: boolean): void {
  for (const [topic, byLocale] of Object.entries(manifest)) {
    for (const locale of catalog.locales) {
      const byTheme = byLocale[locale];
      if (!byTheme) throw new Error(`Help media: missing locale for ${topic} ${locale}`);
      if (partial) continue;
      const missing = catalog.themes.find((theme) => !byTheme[theme]);
      if (missing) {
        throw new Error(`Help media: missing theme for ${topic} ${locale} ${missing}`);
      }
    }
  }
}

export function buildManifest(input: BuildManifestInput): HelpMediaManifest {
  const { catalog, built, existing = {}, partial = false, onRemove = () => {} } = input;
  const merged = new Map<string, ManifestItem>();

  for (const item of flatten(existing)) {
    const part = removedPart(item, catalog);
    if (part) onRemove(`${mediaBaseName(item)}: removed ${part}`);
    else merged.set(mediaBaseName(item), item);
  }
  for (const item of built) {
    const { topic, locale, theme } = item;
    merged.set(mediaBaseName(item), { topic, locale, theme, entry: toEntry(item, catalog) });
  }
  for (const [name, item] of merged) {
    try {
      assertCurrentSteps(item, catalog);
    } catch (error) {
      if (!partial) throw error;
      onRemove((error as Error).message);
      merged.delete(name);
    }
  }

  const manifest = nest(merged.values());
  assertComplete(manifest, catalog, partial);
  return manifest as HelpMediaManifest;
}

/** Media files (`topic.locale.theme.mp4|webp`) that no entry points at; other files never. */
export function unreferencedFiles(manifest: object, files: readonly string[]): string[] {
  const referenced = new Set(
    flatten(manifest)
      .flatMap(({ entry }) => [entry.src, entry.poster])
      .map((url) => url?.split("?")[0].split("/").pop()),
  );
  return files.filter(
    (file) => /^[^.]+\.[^.]+\.[^.]+\.(mp4|webp)$/.test(file) && !referenced.has(file),
  );
}

function sortKeys(value: unknown): unknown {
  if (Array.isArray(value)) return value.map(sortKeys);
  if (value === null || typeof value !== "object") return value;
  return Object.fromEntries(
    Object.entries(value)
      .sort(([a], [b]) => (a < b ? -1 : a > b ? 1 : 0))
      .map(([key, child]) => [key, sortKeys(child)]),
  );
}

/** Stable text of the manifest file: sorted keys, two spaces, trailing newline. */
export function serializeManifest(manifest: object): string {
  return `${JSON.stringify(sortKeys(manifest), null, 2)}\n`;
}
