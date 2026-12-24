/**
 * Full-page navigation helper (`window.location.assign`).
 * Kept as a dedicated module so components can trigger full reloads (OAuth redirect, post-logout,
 * post-account-deletion) and tests can spy on navigation without mutating jsdom's `Location`.
 */
export function navigateTo(url: string): void {
  if (typeof window !== "undefined") {
    window.location.assign(url);
  }
}
