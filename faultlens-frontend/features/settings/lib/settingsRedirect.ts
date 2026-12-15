const PERSONAL_TABS = ["appearance", "account", "notifications"];
const PLATFORM_TABS = ["system", "users"];

/** The one tab of the old `/settings` page that moved into a project (its API keys). */
export const MOVED_API_KEYS_TAB = "apiKeys";

/**
 * Where an old `/settings?tab=…` link goes: personal sections to `/account`, installation
 * sections to `/platform` (an account that is no platform administrator would be refused there,
 * so it lands on `/account`). `apiKeys` is handled by the caller, it needs a project.
 */
export function settingsDestination(tab: string | null, isPlatformAdmin: boolean): string {
  if (tab && PLATFORM_TABS.includes(tab)) {
    return isPlatformAdmin ? `/platform?tab=${tab}` : "/account";
  }
  if (tab && PERSONAL_TABS.includes(tab)) return `/account?tab=${tab}`;
  return "/account";
}
