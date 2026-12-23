import { defineConfig } from "@playwright/test";
import { E2E_BASE_URL } from "./e2e/helpers/env";
import { helpWorkers } from "./scripts/help/workers";

/**
 * Records the help videos (P12 / 6): `pnpm help:record`. Needs the same E2E stack as
 * `playwright.config.ts`, which only picks up `*.spec.ts` and therefore never runs these.
 */
export default defineConfig({
  testDir: "./e2e/help",
  testMatch: "**/*.record.ts",
  outputDir: "./test-results/help",
  // Each variant has its own user and browser context, so they are recorded side by side.
  fullyParallel: true,
  workers: helpWorkers(process.env.HELP_WORKERS),
  forbidOnly: Boolean(process.env.CI),
  retries: 0,
  timeout: 120_000,
  expect: {
    timeout: 15_000,
  },
  reporter: [["list"]],
  use: {
    baseURL: E2E_BASE_URL,
    browserName: "chromium",
    headless: true,
  },
});
