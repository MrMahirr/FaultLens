/**
 * Moves encoded media into the public folder and writes the manifest. Everything goes through a
 * temporary name and a rename, the manifest last, so an interrupted build never leaves half a file
 * or a manifest that points at one.
 */
import { copyFile, mkdir, readdir, rename, rm, writeFile } from "node:fs/promises";
import { join } from "node:path";
import type { HelpMediaManifest } from "../../features/help/types/help.types.ts";
import { serializeManifest, unreferencedFiles } from "./manifest.ts";

export interface PublishInput {
  /** Holds the encoded `files`. */
  workDir: string;
  files: readonly string[];
  publicDir: string;
  manifestPath: string;
  manifest: HelpMediaManifest;
}

/** Returns the media files it deleted because no manifest entry points at them any more. */
export async function publishMedia(input: PublishInput): Promise<string[]> {
  const { workDir, files, publicDir, manifestPath, manifest } = input;
  const staged = files.map((file) => ({
    source: join(workDir, file),
    temporary: join(publicDir, `.${file}.tmp`),
    target: join(publicDir, file),
  }));
  const manifestTemporary = `${manifestPath}.tmp`;

  await mkdir(publicDir, { recursive: true });
  try {
    for (const { source, temporary } of staged) await copyFile(source, temporary);
    for (const { temporary, target } of staged) await rename(temporary, target);
    await writeFile(manifestTemporary, serializeManifest(manifest));
    await rename(manifestTemporary, manifestPath);
  } finally {
    const leftovers = [...staged.map(({ temporary }) => temporary), manifestTemporary];
    await Promise.all(leftovers.map((path) => rm(path, { force: true })));
  }

  const removed = unreferencedFiles(manifest, await readdir(publicDir)).sort();
  for (const file of removed) await rm(join(publicDir, file));
  return removed;
}
