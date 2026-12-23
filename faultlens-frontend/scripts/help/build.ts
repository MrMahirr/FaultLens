/**
 * `pnpm help:build [--partial]`: turns the raw recordings in `e2e/help/.out` into
 * `public/help/<topic>.<locale>.<theme>.{mp4,webp}` and updates the media manifest. Nothing is
 * written unless every recording passes the checks of `manifest.ts`; media that no entry points at
 * any more is deleted.
 */
import { execFile } from "node:child_process";
import { mkdtemp, readFile, readdir, rm } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { parseArgs, promisify } from "node:util";
import { HELP_TOPICS } from "../../features/help/lib/topics.ts";
import { LOCALES } from "../../i18n/config.ts";
import { THEMES } from "../../shared/lib/theme.ts";
import {
  RECORDINGS_DIR,
  buildManifest,
  mediaBaseName,
  parseMediaBaseName,
  type BuiltVideo,
} from "./manifest.ts";
import { publishMedia } from "./publish.ts";

const root = join(import.meta.dirname, "../..");
const recordingsDir = join(root, RECORDINGS_DIR);
const publicDir = join(root, "public/help");
const manifestPath = join(root, "features/help/lib/media.manifest.json");

/** The poster is taken this long before the second step begins, when the first one is done. */
const POSTER_LEAD_MS = 200;

const execFileAsync = promisify(execFile);

async function tool(command: "ffmpeg" | "ffprobe", args: string[]): Promise<string> {
  try {
    const { stdout } = await execFileAsync(command, args, { maxBuffer: 8 * 1024 * 1024 });
    return stdout;
  } catch (error) {
    if ((error as NodeJS.ErrnoException).code === "ENOENT") {
      throw new Error(`${command} is not installed or not on PATH; install ffmpeg and retry.`);
    }
    throw error;
  }
}

interface Timeline {
  durationMs: number;
  steps: Array<{ step: string; startMs: number }>;
}

async function probe(path: string) {
  const out = await tool("ffprobe", [
    ...["-v", "error", "-select_streams", "v:0"],
    ...["-show_entries", "stream=width,height:format=duration", "-of", "json"],
    path,
  ]);
  const { streams, format } = JSON.parse(out) as {
    streams: Array<{ width: number; height: number }>;
    format: { duration: string };
  };
  return {
    width: streams[0].width,
    height: streams[0].height,
    durationMs: Math.round(Number(format.duration) * 1000),
  };
}

async function encode(name: string, workDir: string): Promise<BuiltVideo> {
  const source = join(recordingsDir, `${name}.webm`);
  const timeline = JSON.parse(
    await readFile(join(recordingsDir, `${name}.json`), "utf8"),
  ) as Timeline;
  const videoPath = join(workDir, `${name}.mp4`);
  const posterPath = join(workDir, `${name}.webp`);
  const posterMs = (timeline.steps[1]?.startMs ?? timeline.durationMs) - POSTER_LEAD_MS;

  await tool("ffmpeg", [
    ...["-v", "error", "-y", "-i", source],
    ...["-c:v", "libx264", "-crf", "28", "-preset", "slow", "-pix_fmt", "yuv420p"],
    ...["-movflags", "+faststart", "-an", videoPath],
  ]);
  await tool("ffmpeg", [
    ...["-v", "error", "-y", "-ss", (Math.max(posterMs, 0) / 1000).toFixed(3), "-i", source],
    ...["-frames:v", "1", "-c:v", "libwebp", "-quality", "82", posterPath],
  ]);

  return {
    ...parseMediaBaseName(name),
    ...(await probe(videoPath)),
    video: await readFile(videoPath),
    poster: await readFile(posterPath),
    chapters: timeline.steps,
  };
}

function printTable(built: readonly BuiltVideo[]): void {
  const kb = (bytes: number) => `${(bytes / 1024).toFixed(1)} KB`;
  const row = (name: string, seconds: string, video: string, poster: string) =>
    console.log(
      `${name.padEnd(36)}${seconds.padStart(8)}${video.padStart(12)}${poster.padStart(12)}`,
    );
  const videoTotal = built.reduce((sum, item) => sum + item.video.byteLength, 0);
  const posterTotal = built.reduce((sum, item) => sum + item.poster.byteLength, 0);

  row("recording", "length", "mp4", "webp");
  for (const item of built) {
    row(
      mediaBaseName(item),
      `${(item.durationMs / 1000).toFixed(1)} s`,
      kb(item.video.byteLength),
      kb(item.poster.byteLength),
    );
  }
  row(`total (${built.length})`, "", kb(videoTotal), kb(posterTotal));
  row("mean", "", kb(videoTotal / built.length), kb(posterTotal / built.length));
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
    const built: BuiltVideo[] = [];
    for (const name of names) built.push(await encode(name, workDir));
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
      files: names.flatMap((name) => [`${name}.mp4`, `${name}.webp`]),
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
