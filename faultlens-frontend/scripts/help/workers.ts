const DEFAULT_WORKERS = 4;

/**
 * Variants recorded at the same time (`HELP_WORKERS`). They run inside one Playwright run:
 * separate processes would delete each other's artifacts in the output directory.
 */
export function helpWorkers(value: string | undefined): number {
  if (!value) return DEFAULT_WORKERS;
  return /^[1-9]\d*$/.test(value) ? Number(value) : 1;
}
