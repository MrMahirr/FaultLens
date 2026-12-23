/**
 * `pnpm help:build [--partial]`: turns the raw recordings in `e2e/help/.out` into
 * `public/help/<topic>.<locale>.<theme>.{mp4,webp}` and updates the media manifest. Nothing is
 * written unless every recording passes the checks of `manifest.ts`; media that no entry points at
 * any more is deleted.
 */
import { mkdtemp, readFile, readdir, rm } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { parseArgs } from "node:util";
import { HELP_TOPICS } from "../../features/help/lib/topics.ts";
import { LOCALES } from "../../i18n/config.ts";
import { THEMES } from "../../shared/lib/theme.ts";
import { encode, tool } from "./encode.ts";
import {
  RECORDINGS_DIR,
  buildManifest,
  mediaBaseName,
  mediaFiles,
  type BuiltMedia,
} from "./manifest.ts";
import { publishMedia } from "./publish.ts";

const root = join(import.meta.dirname, "../..");
const recordingsDir = join(root, RECORDINGS_DIR);
const publicDir = join(root, "public/help");
const manifestPath = join(root, "features/help/lib/media.manifest.json");

const kb = (bytes: number) => `${(bytes / 1024).toFixed(1)} KB`;

function row(name: string, length: string, video: string, webp: string): void {
  console.log(`${name.padEnd(36)}${length.padStart(8)}${video.padStart(12)}${webp.padStart(12)}`);
}

/** Bytes of the mp4 (none for an image) and of the webp (the poster or the image itself). */
function sizes(item: BuiltMedia) {
  return item.kind === "video"
    ? { video: item.video.byteLength, webp: item.poster.byteLength }
    : { video: 0, webp: item.image.byteLength };
}

function printTable(built: readonly BuiltMedia[]): void {
  const videos = built.filter((item) => item.kind === "video").length;
  const videoTotal = built.reduce((sum, item) => sum + sizes(item).video, 0);
  const webpTotal = built.reduce((sum, item) => sum + sizes(item).webp, 0);

  row("recording", "length", "mp4", "webp");
  for (const item of built) {
    const { video, webp } = sizes(item);
    const length = item.kind === "video" ? `${(item.durationMs / 1000).toFixed(1)} s` : "image";
    row(mediaBaseName(item), length, item.kind === "video" ? kb(video) : "", kb(webp));
  }
  row(`total (${built.length})`, "", kb(videoTotal), kb(webpTotal));
  row("mean", "", videos ? kb(videoTotal / videos) : "", kb(webpTotal / built.length));
}

async function main(): Promise<void> {
  const { values } = parseArgs({ options: { partial: { type: "boolean", default: false } } });
  await tool("ffmpeg", ["-version"]);

  const names = (await readdir(recordingsDir).catch(() => [] as string[]))
    .filter((file) => file.endsWith(".json"))
    .map((file) => file.slice(0, -".json".length))
    .sort();
  if (names.length === 0) {
    throw new Error(`No recordings in ${RECORDINGS_DIR}; run "pnpm help:record" first.`);
  }

  const workDir = await mkdtemp(join(tmpdir(), "faultlens-help-"));
  try {
    const built: BuiltMedia[] = [];
    for (const name of names) built.push(await encode(name, { recordingsDir, workDir }));
    printTable(built);

    const manifest = buildManifest({
      catalog: { topics: HELP_TOPICS, locales: LOCALES, themes: THEMES },
      existing: JSON.parse(await readFile(manifestPath, "utf8")) as object,
      partial: values.partial,
      built,
      onRemove: (message) => console.warn(`Warning: dropped from the manifest, ${message}`),
    });

    const removed = await publishMedia({
      workDir,
      files: built.flatMap(mediaFiles),
      publicDir,
      manifestPath,
      manifest,
    });
    for (const file of removed) console.log(`Removed unreferenced public/help/${file}`);
  } finally {
    await rm(workDir, { recursive: true, force: true });
  }
}

main().catch((error: unknown) => {
  console.error(error instanceof Error ? error.message : error);
  process.exit(1);
});
