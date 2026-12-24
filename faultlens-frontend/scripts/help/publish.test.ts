import { mkdtemp, readFile, readdir, rm, writeFile } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { afterEach, beforeEach, describe, expect, it } from "vitest";
import type { HelpMediaManifest } from "../../features/help/types/help.types";
import { publishMedia } from "./publish";

const manifest: HelpMediaManifest = {
  "alarm-rule": {
    tr: {
      sahil: {
        kind: "video",
        src: "/help/alarm-rule.tr.sahil.mp4?v=1",
        poster: "/help/alarm-rule.tr.sahil.webp?v=2",
        width: 960,
        height: 600,
      },
    },
  },
};
const files = ["alarm-rule.tr.sahil.mp4", "alarm-rule.tr.sahil.webp"];

let root: string;
let workDir: string;
let publicDir: string;
let manifestPath: string;

beforeEach(async () => {
  root = await mkdtemp(join(tmpdir(), "help-publish-test-"));
  workDir = await mkdtemp(join(root, "work-"));
  publicDir = join(root, "public", "help");
  manifestPath = join(root, "media.manifest.json");
  await writeFile(manifestPath, "{}\n");
  for (const file of files) await writeFile(join(workDir, file), `new ${file}`);
});

afterEach(async () => {
  await rm(root, { recursive: true, force: true });
});

const publish = (overrides: Partial<Parameters<typeof publishMedia>[0]> = {}) =>
  publishMedia({ workDir, files, publicDir, manifestPath, manifest, ...overrides });

describe("publishMedia", () => {
  it("writes the media and the manifest and leaves no temporary files", async () => {
    await expect(publish()).resolves.toEqual([]);

    expect((await readdir(publicDir)).sort()).toEqual(files);
    expect(await readFile(join(publicDir, files[0]), "utf8")).toBe(`new ${files[0]}`);
    expect(await readFile(manifestPath, "utf8")).toContain("alarm-rule.tr.sahil.mp4?v=1");
    expect((await readdir(root)).filter((name) => name.endsWith(".tmp"))).toEqual([]);
  });

  it("deletes only unreferenced media files and reports them", async () => {
    await publish();
    await writeFile(join(publicDir, "old-topic.tr.sahil.mp4"), "old");
    await writeFile(join(publicDir, "keep.txt"), "mine");

    await expect(publish()).resolves.toEqual(["old-topic.tr.sahil.mp4"]);
    expect((await readdir(publicDir)).sort()).toEqual([...files, "keep.txt"].sort());
  });

  it("changes nothing when a file cannot be copied", async () => {
    await publish();
    await writeFile(join(publicDir, "old-topic.tr.sahil.mp4"), "old");
    await writeFile(manifestPath, "before\n");
    await writeFile(join(workDir, files[0]), "second take");

    await expect(publish({ files: [files[0], "missing.tr.sahil.mp4"] })).rejects.toThrow(/ENOENT/);

    expect((await readdir(publicDir)).sort()).toEqual([...files, "old-topic.tr.sahil.mp4"].sort());
    expect(await readFile(join(publicDir, files[0]), "utf8")).toBe(`new ${files[0]}`);
    expect(await readFile(manifestPath, "utf8")).toBe("before\n");
  });

  it("keeps the old files when the manifest cannot be written", async () => {
    await publish();
    await writeFile(join(publicDir, "old-topic.tr.sahil.mp4"), "old");

    await expect(publish({ manifestPath: join(root, "nope", "m.json") })).rejects.toThrow(/ENOENT/);
    expect(await readdir(publicDir)).toContain("old-topic.tr.sahil.mp4");
  });
});
