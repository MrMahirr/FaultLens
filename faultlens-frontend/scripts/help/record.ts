/**
 * `pnpm help:record [topic] [--theme id] [--locale tr|en]` records the help videos against the
 * running E2E stack (E2E_BASE_URL / E2E_API_URL / E2E_MAILPIT_URL). `--dry` (`pnpm help:check`)
 * only walks through the flows.
 */
import { spawnSync } from "node:child_process";
import { join } from "node:path";
import { parseArgs } from "node:util";
import { HELP_TOPICS } from "../../features/help/lib/topics.ts";
import { LOCALES } from "../../i18n/config.ts";
import { THEMES } from "../../shared/lib/theme.ts";

const root = join(import.meta.dirname, "../..");

function fail(message: string): never {
  console.error(message);
  process.exit(1);
}

function checked(kind: string, value: string | undefined, known: readonly string[]): string {
  if (value !== undefined && !known.includes(value)) {
    fail(`Unknown ${kind} "${value}". Use one of: ${known.join(", ")}`);
  }
  return value ?? "";
}

const { values, positionals } = parseArgs({
  allowPositionals: true,
  options: {
    theme: { type: "string" },
    locale: { type: "string" },
    dry: { type: "boolean", default: false },
  },
});
if (positionals.length > 1) fail("Give at most one topic.");

const result = spawnSync(
  process.execPath,
  [join(root, "node_modules/@playwright/test/cli.js"), "test", "-c", "playwright.help.config.ts"],
  {
    cwd: root,
    stdio: "inherit",
    env: {
      ...process.env,
      HELP_TOPIC: checked("topic", positionals[0], Object.keys(HELP_TOPICS)),
      HELP_THEME: checked("theme", values.theme, THEMES),
      HELP_LOCALE: checked("locale", values.locale, LOCALES),
      HELP_DRY: values.dry ? "1" : (process.env.HELP_DRY ?? ""),
    },
  },
);
process.exit(result.status ?? 1);
