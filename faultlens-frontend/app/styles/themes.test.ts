import { readFileSync } from "node:fs";
import { dirname, resolve } from "node:path";
import { fileURLToPath } from "node:url";
import { describe, expect, it } from "vitest";
import { DEFAULT_THEME, THEMES } from "@/shared/lib/theme";

const css = readFileSync(resolve(dirname(fileURLToPath(import.meta.url)), "themes.css"), "utf8");

function parseThemes(source: string) {
  const clean = source.replace(/\/\*[\s\S]*?\*\//g, "");
  const selectorIds = [...clean.matchAll(/\[data-theme="([^"]+)"\]/g)].map((m) => m[1]);
  const blocks = new Map<string, Map<string, string>>();

  for (const match of clean.matchAll(/\[data-theme="([^"]+)"\]\s*\{([^}]*)\}/g)) {
    const [, id, body] = match;
    const tokens = new Map<string, string>();
    for (const prop of body.matchAll(/(--[a-z0-9-]+)\s*:\s*([^;]+);/g)) {
      tokens.set(prop[1], prop[2].trim());
    }
    blocks.set(id, tokens);
  }

  return { selectorIds, blocks };
}

function parseHex(value: string): [number, number, number] {
  const hex = value.trim();
  if (/^#[0-9a-f]{3}$/i.test(hex)) {
    return [
      parseInt(hex[1] + hex[1], 16),
      parseInt(hex[2] + hex[2], 16),
      parseInt(hex[3] + hex[3], 16),
    ];
  }
  if (/^#[0-9a-f]{6}$/i.test(hex)) {
    return [
      parseInt(hex.slice(1, 3), 16),
      parseInt(hex.slice(3, 5), 16),
      parseInt(hex.slice(5, 7), 16),
    ];
  }
  throw new Error(`Expected hex colour, got "${value}"`);
}

function linearize(channel: number): number {
  const s = channel / 255;
  return s <= 0.04045 ? s / 12.92 : ((s + 0.055) / 1.055) ** 2.4;
}

function luminance(hex: string): number {
  const [r, g, b] = parseHex(hex);
  return 0.2126 * linearize(r) + 0.7152 * linearize(g) + 0.0722 * linearize(b);
}

function contrastRatio(a: string, b: string): number {
  const l1 = luminance(a);
  const l2 = luminance(b);
  return (Math.max(l1, l2) + 0.05) / (Math.min(l1, l2) + 0.05);
}

const FG_TOKENS = [
  "--fg",
  "--fg-2",
  "--fg-3",
  "--fg-4",
  "--signal-ink",
  "--ok",
  "--warn",
  "--err",
  "--crit",
  "--info",
  "--ai",
] as const;

const BG_TOKENS = ["--bg", "--bg-2", "--surface", "--raised", "--sunken"] as const;

describe("app/styles/themes.css", () => {
  const { selectorIds, blocks } = parseThemes(css);

  it("defines exactly one block per THEMES id and no others", () => {
    expect(selectorIds).toEqual([...THEMES]);
    expect([...blocks.keys()]).toEqual([...THEMES]);
  });

  it("gives the :root fallback no specificity, so it cannot override a chosen theme", () => {
    const rules = css.replace(/\/\*[\s\S]*?\*\//g, "");
    expect(rules.match(/[^\s]*:root[^\s]*/g)).toEqual([":where(:root),"]);
    expect(rules).toMatch(new RegExp(`:where\\(:root\\),\\s*\\[data-theme="${DEFAULT_THEME}"\\]`));
  });

  it("defines the exact same token set in every theme block", () => {
    const reference = [...(blocks.get(THEMES[0])?.keys() ?? [])].sort();
    expect(reference.length).toBeGreaterThan(0);
    for (const id of THEMES) {
      const keys = [...(blocks.get(id)?.keys() ?? [])].sort();
      expect(keys, id).toEqual(reference);
    }
  });

  it("meets contrast requirements across all themes", () => {
    for (const id of THEMES) {
      const tokens = blocks.get(id);
      expect(tokens, id).toBeDefined();
      if (!tokens) continue;

      for (const bg of BG_TOKENS) {
        const bgHex = tokens.get(bg);
        expect(bgHex, `${id} ${bg}`).toBeDefined();
        for (const fg of FG_TOKENS) {
          const fgHex = tokens.get(fg);
          expect(fgHex, `${id} ${fg}`).toBeDefined();
          expect(
            contrastRatio(fgHex!, bgHex!),
            `${id}: ${fg} (${fgHex}) on ${bg} (${bgHex})`,
          ).toBeGreaterThanOrEqual(4.5);
        }
      }

      const primaryFg = tokens.get("--primary-fg")!;
      const primaryBg = tokens.get("--primary-bg")!;
      expect(
        contrastRatio(primaryFg, primaryBg),
        `${id}: --primary-fg (${primaryFg}) on --primary-bg (${primaryBg})`,
      ).toBeGreaterThanOrEqual(4.5);

      const line = tokens.get("--line")!;
      const surface = tokens.get("--surface")!;
      expect(
        contrastRatio(line, surface),
        `${id}: --line (${line}) on --surface (${surface})`,
      ).toBeGreaterThanOrEqual(1.95);
    }
  });
});
