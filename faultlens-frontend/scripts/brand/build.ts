/**
 * `pnpm brand:build` writes app/icon.svg, app/apple-icon.png and app/favicon.ico from the mark in
 * shared/lib/brand.ts. Rasterised with Playwright's Chromium (`pnpm e2e:install`).
 */
import { writeFile } from "node:fs/promises";
import { join } from "node:path";
import { chromium } from "@playwright/test";
import { brandIconSvg } from "../../shared/lib/brand.ts";

const app = join(import.meta.dirname, "../../app");

/** ICO container with PNG entries (RGBA, sizes below 256). */
function ico(images: { size: number; png: Buffer }[]): Buffer {
  const header = Buffer.alloc(6 + images.length * 16);
  header.writeUInt16LE(1, 2);
  header.writeUInt16LE(images.length, 4);
  let offset = header.length;
  images.forEach(({ size, png }, i) => {
    const entry = 6 + i * 16;
    header.writeUInt8(size, entry);
    header.writeUInt8(size, entry + 1);
    header.writeUInt16LE(1, entry + 4);
    header.writeUInt16LE(32, entry + 6);
    header.writeUInt32LE(png.length, entry + 8);
    header.writeUInt32LE(offset, entry + 12);
    offset += png.length;
  });
  return Buffer.concat([header, ...images.map((image) => image.png)]);
}

const browser = await chromium.launch();
const page = await browser.newPage();

async function render(svg: string, size: number): Promise<Buffer> {
  await page.setViewportSize({ width: size, height: size });
  await page.setContent(`<style>body{margin:0}svg{display:block;width:100vw}</style>${svg}`);
  return page.screenshot({ omitBackground: true });
}

const icon = brandIconSvg();
const favicons = [];
for (const size of [16, 32, 48]) favicons.push({ size, png: await render(icon, size) });
await writeFile(join(app, "icon.svg"), icon);
await writeFile(join(app, "favicon.ico"), ico(favicons));
// iOS rounds the corners itself; the padding leaves the mark at 60% of the tile.
await writeFile(
  join(app, "apple-icon.png"),
  await render(brandIconSvg({ padding: 3, radius: 0 }), 180),
);
await browser.close();
