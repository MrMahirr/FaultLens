import { readdirSync, readFileSync } from "node:fs";
import { join, relative } from "node:path";
import { isValidElement, type ReactElement, type ReactNode } from "react";
import { NextIntlClientProvider } from "next-intl";
import { describe, expect, it, vi } from "vitest";
import type { Locale } from "@/i18n/config";
import { MESSAGES } from "@/messages";
import {
  HelpMessagesProvider,
  type HelpMessagesProviderProps,
} from "@/features/help/providers/HelpMessagesProvider";
import DashboardLayout from "./(dashboard)/layout";
import RootLayout from "./layout";
import WorkspaceHomePage from "./w/[workspace]/page";
import ProjectLayout from "./w/[workspace]/p/[project]/layout";
import WorkspaceSettingsLayout from "./w/[workspace]/settings/layout";

let activeLocale: Locale = "tr";

vi.mock("./fonts", () => ({ fontVariables: "mock-fonts" }));
vi.mock("./globals.css", () => ({}));
vi.mock("next-intl/server", () => ({
  getLocale: vi.fn(async () => activeLocale),
  getMessages: vi.fn(async () => MESSAGES[activeLocale]),
  getTimeZone: vi.fn(async () => "Europe/Istanbul"),
  getTranslations: vi.fn(),
}));

interface IntlProviderProps {
  locale?: string;
  messages?: Record<string, unknown>;
  timeZone?: string;
  children?: ReactNode;
}

function findIntlProvider(node: ReactNode): ReactElement<IntlProviderProps> | null {
  if (!isValidElement<{ children?: ReactNode }>(node)) return null;
  if (node.type === NextIntlClientProvider) {
    return node as ReactElement<IntlProviderProps>;
  }
  const { children } = node.props;
  if (Array.isArray(children)) {
    for (const child of children) {
      const found = findIntlProvider(child);
      if (found) return found;
    }
    return null;
  }
  return findIntlProvider(children);
}

const SOURCE_ROOTS = ["app", "features", "shared"] as const;
const TEST_FILE_RE = /\.(?:test|spec)\.[cm]?[jt]sx?$/;
const HELP_MESSAGES_ALLOWLIST = new Set(["features/help/lib/helpMessages.ts"]);

const MESSAGES_SPECIFIER = `["'](?:@/messages(?:/index(?:\\.ts)?)?|(?:\\.\\.?/)+messages(?:/index(?:\\.ts)?)?)["']`;
const HELP_JSON_SPECIFIER = `["'\`](?:@/messages/[^/"'\`]+/help(?:\\.json)?|(?:\\.\\.?/)+messages/[^/"'\`]+/help(?:\\.json)?)["'\`]`;

function buildRuntimeImportMatchers(specifierPattern: string) {
  return {
    staticRe: new RegExp(
      `\\b(?:import|export)\\s+([^;"'\`]*?)\\s+from\\s+${specifierPattern}`,
      "g",
    ),
    sideEffectRe: new RegExp(`\\bimport\\s+${specifierPattern}`),
    dynamicRe: new RegExp(`\\bimport\\s*\\(\\s*${specifierPattern}\\s*[,)]`),
  };
}

const MESSAGES_MATCHERS = buildRuntimeImportMatchers(MESSAGES_SPECIFIER);
const HELP_JSON_MATCHERS = buildRuntimeImportMatchers(HELP_JSON_SPECIFIER);

function collectSourceFiles(dir: string): string[] {
  const results: string[] = [];
  for (const entry of readdirSync(dir, { withFileTypes: true })) {
    const fullPath = join(dir, entry.name);
    if (entry.isDirectory()) {
      results.push(...collectSourceFiles(fullPath));
    } else if (/\.[cm]?[jt]sx?$/.test(entry.name) && !TEST_FILE_RE.test(entry.name)) {
      results.push(fullPath);
    }
  }
  return results;
}

/** True when `source` imports or re-exports runtime values matching `matchers`. */
function hasRuntimeImport(
  source: string,
  matchers: ReturnType<typeof buildRuntimeImportMatchers>,
): boolean {
  const code = source.replace(/\/\*[\s\S]*?\*\//g, "").replace(/\/\/.*$/gm, "");
  if (matchers.sideEffectRe.test(code) || matchers.dynamicRe.test(code)) {
    return true;
  }
  for (const match of code.matchAll(matchers.staticRe)) {
    const clause = match[1].trim();
    if (/^type\b/.test(clause)) continue;
    if (clause.startsWith("{") && clause.endsWith("}")) {
      const specifiers = clause
        .slice(1, -1)
        .split(",")
        .map((spec) => spec.trim())
        .filter(Boolean);
      if (specifiers.length > 0 && specifiers.every((spec) => /^type\s+/.test(spec))) {
        continue;
      }
    }
    return true;
  }
  return false;
}

/** True when `source` imports or re-exports runtime values from the full `@/messages` barrel. */
function hasRuntimeMessagesImport(source: string): boolean {
  return hasRuntimeImport(source, MESSAGES_MATCHERS);
}

/** True when `source` imports or re-exports runtime values from `messages/<locale>/help.json`. */
function hasRuntimeHelpJsonImport(source: string): boolean {
  return hasRuntimeImport(source, HELP_JSON_MATCHERS);
}

describe("RootLayout message scoping", () => {
  it.each(["tr", "en"] as const)(
    "omits the help namespace from root provider messages for %s",
    async (locale) => {
      activeLocale = locale;
      const tree = await RootLayout({ children: null });
      const provider = findIntlProvider(tree);

      expect(provider).not.toBeNull();
      expect(provider!.props.locale).toBe(locale);
      expect(provider!.props.timeZone).toBe("Europe/Istanbul");
      expect(provider!.props.messages).toBeDefined();
      expect("help" in provider!.props.messages!).toBe(false);
      expect(Object.keys(provider!.props.messages!).sort()).toEqual(
        Object.keys(MESSAGES[locale])
          .filter((key) => key !== "help")
          .sort(),
      );
      // Does not mutate the shared MESSAGES table.
      expect("help" in MESSAGES[locale]).toBe(true);
    },
  );
});

describe("HelpMessagesProvider route boundaries", () => {
  const child = <div data-testid="child" />;
  const workspaceParams = Promise.resolve({ workspace: "acme" });
  const projectParams = Promise.resolve({ workspace: "acme", project: "api" });

  const boundaries: Array<[string, () => Promise<ReactNode>]> = [
    ["app/(dashboard)/layout.tsx", () => DashboardLayout({ children: child })],
    [
      "app/w/[workspace]/settings/layout.tsx",
      () => WorkspaceSettingsLayout({ params: workspaceParams, children: child }),
    ],
    [
      "app/w/[workspace]/p/[project]/layout.tsx",
      () => ProjectLayout({ params: projectParams, children: child }),
    ],
    ["app/w/[workspace]/page.tsx", () => WorkspaceHomePage({ params: workspaceParams })],
  ];

  describe.each(boundaries)("%s", (_name, renderBoundary) => {
    it.each(["tr", "en"] as const)(
      "renders HelpMessagesProvider with %s help messages at its root",
      async (locale) => {
        activeLocale = locale;
        const tree = await renderBoundary();

        expect(isValidElement(tree)).toBe(true);
        const root = tree as ReactElement<HelpMessagesProviderProps>;
        expect(root.type).toBe(HelpMessagesProvider);
        expect(root.props.help).toEqual(MESSAGES[locale].help);
        expect(isValidElement(root.props.children)).toBe(true);
      },
    );
  });
});

describe("client bundle message guard", () => {
  it("keeps app, features, and shared modules free of runtime @/messages imports", () => {
    const root = process.cwd();
    const offenders: string[] = [];

    for (const dir of SOURCE_ROOTS) {
      for (const file of collectSourceFiles(join(root, dir))) {
        const source = readFileSync(file, "utf8");
        if (hasRuntimeMessagesImport(source)) {
          offenders.push(relative(root, file).replace(/\\/g, "/"));
        }
      }
    }

    expect(offenders).toEqual([]);
  });

  it("allows only features/help/lib/helpMessages.ts to import messages/<locale>/help.json", () => {
    const root = process.cwd();
    const offenders: string[] = [];

    for (const dir of SOURCE_ROOTS) {
      for (const file of collectSourceFiles(join(root, dir))) {
        const relPath = relative(root, file).replace(/\\/g, "/");
        if (HELP_MESSAGES_ALLOWLIST.has(relPath)) continue;
        const source = readFileSync(file, "utf8");
        if (hasRuntimeHelpJsonImport(source)) {
          offenders.push(relPath);
        }
      }
    }

    expect(offenders).toEqual([]);
  });

  it("distinguishes runtime barrel imports from type-only and per-area JSON imports", () => {
    expect(hasRuntimeMessagesImport('import { MESSAGES } from "@/messages";')).toBe(true);
    expect(hasRuntimeMessagesImport('import { MESSAGES, type Messages } from "@/messages";')).toBe(
      true,
    );
    expect(hasRuntimeMessagesImport('import * as m from "@/messages";')).toBe(true);
    expect(hasRuntimeMessagesImport('import { MESSAGES } from "../messages/index";')).toBe(true);
    expect(hasRuntimeMessagesImport('const m = await import("@/messages");')).toBe(true);
    expect(hasRuntimeMessagesImport('export { MESSAGES } from "@/messages";')).toBe(true);

    expect(hasRuntimeMessagesImport('import type { Messages } from "@/messages";')).toBe(false);
    expect(hasRuntimeMessagesImport('import { type Messages } from "@/messages";')).toBe(false);
    expect(
      hasRuntimeMessagesImport(
        'import { useLocale } from "next-intl";\nimport type { Messages } from "@/messages";',
      ),
    ).toBe(false);
    expect(hasRuntimeMessagesImport('import trCommon from "@/messages/tr/common.json";')).toBe(
      false,
    );
    expect(hasRuntimeMessagesImport('// import { MESSAGES } from "@/messages";')).toBe(false);
  });

  it("detects runtime imports of messages/<locale>/help.json while allowing non-help JSON", () => {
    expect(hasRuntimeHelpJsonImport('import help from "@/messages/en/help.json";')).toBe(true);
    expect(hasRuntimeHelpJsonImport('import help from "@/messages/tr/help";')).toBe(true);
    expect(hasRuntimeHelpJsonImport('import help from "../../messages/en/help.json";')).toBe(true);
    expect(hasRuntimeHelpJsonImport('import "@/messages/en/help.json";')).toBe(true);
    expect(hasRuntimeHelpJsonImport('const h = await import("@/messages/tr/help.json");')).toBe(
      true,
    );
    expect(
      hasRuntimeHelpJsonImport("const h = await import(`@/messages/${locale}/help.json`);"),
    ).toBe(true);
    expect(
      hasRuntimeHelpJsonImport(
        'const h = await import("@/messages/en/help.json", { with: { type: "json" } });',
      ),
    ).toBe(true);
    expect(hasRuntimeHelpJsonImport('export { default } from "@/messages/en/help.json";')).toBe(
      true,
    );

    expect(hasRuntimeHelpJsonImport('import type Help from "@/messages/en/help.json";')).toBe(
      false,
    );
    expect(hasRuntimeHelpJsonImport('import trCommon from "@/messages/tr/common.json";')).toBe(
      false,
    );
    expect(
      hasRuntimeHelpJsonImport(
        'import { getHelpMessages } from "@/features/help/lib/helpMessages";',
      ),
    ).toBe(false);
    expect(hasRuntimeHelpJsonImport('// import help from "@/messages/en/help.json";')).toBe(false);
  });
});
