/** What the triage and overview scenarios share: a small web shop that sends its logs. */
import { expect, type Page } from "@playwright/test";
import type { Locale } from "../../../i18n/config";
import type { FaultLensApi, ProvisionedUser } from "../../helpers/api";
import type { Translator } from "../recorder";
import { createDemoUser } from "./demo";

export interface ShopRecord {
  message: string;
  severity: "DEBUG" | "INFO" | "WARN" | "ERROR" | "CRITICAL";
}

export interface Shop {
  user: ProvisionedUser;
  /** Sends records as one of the shop's services, each service being an HTTP source. */
  send(service: string, records: ShopRecord[]): Promise<void>;
}

export async function createShop(
  api: FaultLensApi,
  locale: Locale,
  services: string[],
): Promise<Shop> {
  const user = await createDemoUser(api, locale);
  const keys = new Map<string, string>();
  for (const service of services) {
    const source = await api.createHttpSource(user.token, user.project.id, service);
    const key = await api.createIngestApiKey(user.token, user.project.id, source.id, service);
    keys.set(service, key.token);
  }
  return {
    user,
    async send(service, records) {
      const key = keys.get(service);
      if (!key) throw new Error(`The shop has no service "${service}"`);
      await api.ingest(
        key,
        records.map((record) => ({ ...record, service_name: service })),
      );
    },
  };
}

/** Waits until a paged list of the project holds at least `count` items. */
export async function waitForCount(
  api: FaultLensApi,
  user: ProvisionedUser,
  path: string,
  count: number,
): Promise<void> {
  await expect
    .poll(
      async () => {
        const res = await api.rawGet(path, user.token, user.project.id);
        const body = (await res.json()) as { data?: { content?: unknown[] } };
        return body.data?.content?.length ?? 0;
      },
      { timeout: 60_000, message: `${count} items at ${path}` },
    )
    .toBeGreaterThanOrEqual(count);
}

export const GROUPS_PATH = "/logs/groups?page=0&size=50";
export const ANALYSES_PATH = "/analyses?page=0&size=50";

export function projectUrl(user: ProvisionedUser, section: string): string {
  return `/w/${user.workspace.slug}/p/${user.project.slug}/${section}`;
}

/** The sidebar is behind a button at the recorded width. */
export function navigation(page: Page, t: Translator) {
  return {
    menu: page.getByRole("button", { name: t("shell.toggleMenu") }),
    /** Only the sidebar's: the bell and the breadcrumbs carry the same names. */
    link: (name: "logs" | "alarms") =>
      page.getByRole("link", { name: t(`nav.${name}`), exact: true }).and(page.locator(".nav")),
    groups: page
      .getByRole("navigation", { name: t("logs.nav.label") })
      .getByRole("link", { name: t("logs.nav.groups") }),
  };
}
