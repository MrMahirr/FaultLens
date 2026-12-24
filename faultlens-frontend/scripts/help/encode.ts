/** Turns one raw take from the recordings folder into the files the app serves. */
import { execFile } from "node:child_process";
import { readFile } from "node:fs/promises";
import { join } from "node:path";
import { promisify } from "node:util";
import {
  parseMediaBaseName,
  type BuiltImage,
  type BuiltMedia,
  type BuiltVideo,
} from "./manifest.ts";

/**
 * The poster is taken this long before the second step begins: the first step is done, but the
 * screen has not started to change to the next one.
 */
const POSTER_LEAD_MS = 600;

const execFileAsync = promisify(execFile);

export async function tool(command: "ffmpeg" | "ffprobe", args: string[]): Promise<string> {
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

/** What the recorder writes next to a take: a video's timeline or an image's marked steps. */
type Take =
  | { kind: "image"; steps?: string[] }
  | { kind?: "video"; durationMs: number; steps: Array<{ step: string; startMs: number }> };

export interface EncodeFolders {
  recordingsDir: string;
  workDir: string;
}

async function probe(path: string) {
  const out = await tool("ffprobe", [
    ...["-v", "error", "-select_streams", "v:0"],
    ...["-show_entries", "stream=width,height:format=duration", "-of", "json"],
    path,
  ]);
  const { streams, format } = JSON.parse(out) as {
    streams: Array<{ width: number; height: number }>;
    format: { duration?: string };
  };
  return {
    width: streams[0].width,
    height: streams[0].height,
    durationMs: Math.round(Number(format.duration) * 1000),
  };
}

async function encodeImage(
  name: string,
  take: Extract<Take, { kind: "image" }>,
  { recordingsDir, workDir }: EncodeFolders,
): Promise<BuiltImage> {
  const imagePath = join(workDir, `${name}.webp`);
  // Lossless keeps interface text crisp, and flat screens stay well under the size limit.
  await tool("ffmpeg", [
    ...["-v", "error", "-y", "-i", join(recordingsDir, `${name}.png`)],
    ...["-c:v", "libwebp", "-lossless", "1", imagePath],
  ]);
  const { width, height } = await probe(imagePath);
  return {
    kind: "image",
    ...parseMediaBaseName(name),
    width,
    height,
    image: await readFile(imagePath),
    // A take from before the steps were written fails the build's step check.
    steps: take.steps ?? [],
  };
}

async function encodeVideo(
  name: string,
  take: Exclude<Take, { kind: "image" }>,
  { recordingsDir, workDir }: EncodeFolders,
): Promise<BuiltVideo> {
  const source = join(recordingsDir, `${name}.webm`);
  const videoPath = join(workDir, `${name}.mp4`);
  const posterPath = join(workDir, `${name}.webp`);
  const posterMs = (take.steps[1]?.startMs ?? take.durationMs) - POSTER_LEAD_MS;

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
    kind: "video",
    ...parseMediaBaseName(name),
    ...(await probe(videoPath)),
    video: await readFile(videoPath),
    poster: await readFile(posterPath),
    chapters: take.steps,
  };
}

export async function encode(name: string, folders: EncodeFolders): Promise<BuiltMedia> {
  const json = await readFile(join(folders.recordingsDir, `${name}.json`), "utf8");
  const take = JSON.parse(json) as Take;
  return take.kind === "image"
    ? encodeImage(name, take, folders)
    : encodeVideo(name, take, folders);
}
