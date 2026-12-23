import { defineConfig } from "@playwright/test";
import { E2E_BASE_URL } from "./e2e/helpers/env";

/**
 * Records the help videos (P12 / 6): `pnpm help:record`. Needs the same E2E stack as
 * `playwright.config.ts`, which only picks up `*.spec.ts` and therefore never runs these.
 */
export default defineConfig({
  testDir: "./e2e/help",
  testMatch: "**/*.record.ts",
  outputDir: "./test-results/help",
  fullyParallel: false,
  workers: 1,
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
