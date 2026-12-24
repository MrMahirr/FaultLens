/** What the triage and overview scenarios share: a small web shop that sends its logs. */
import { expect, type Page } from "@playwright/test";
import type { Locale } from "../../../i18n/config";
import type { FaultLensApi, ProvisionedUser } from "../../helpers/api";
import { answerChanged, type HelpMocks } from "../mocks";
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

/** The rule engine writes in Turkish whatever the language of the person reading. */
const RULE_TEXTS_IN_ENGLISH: Array<[string, string]> = [
  [
    "Veritabani baglanti havuzu yetersiz veya DB yanit vermiyor.",
    "The database connection pool is too small, or the database is not responding.",
  ],
  [
    "HikariCP pool boyutunu artir, uzun suren sorgulari ve connection leak'leri kontrol et.",
    "Raise the HikariCP pool size and look for long-running queries and connection leaks.",
  ],
  [
    "Bagimli servis veya veritabanina ulasilamiyor.",
    "A dependent service or the database cannot be reached.",
  ],
  [
    "Network policy, servis health durumu ve firewall kurallarini kontrol et.",
    "Check the network policy, the health of the service and the firewall rules.",
  ],
  ["Bilinmeyen hata", "Unknown error"],
  [
    "Log detaylarini, son deployment kayitlarini ve bagimli servis durumlarini birlikte incele.",
    "Look at the log details, recent deployments and dependent services together.",
  ],
];

/** Shows the rule engine's answers in the language of an English recording. */
export async function showAnalysesInEnglish(
  mocks: HelpMocks,
  locale: Locale,
  path: RegExp,
): Promise<void> {
  if (locale !== "en") return;
  await mocks.on("GET", path, (route) =>
    answerChanged<object>(route, (data) => translate(data as Record<string, unknown>)),
  );
}

function translate(node: Record<string, unknown>): void {
  for (const [key, value] of Object.entries(node)) {
    if (typeof value === "string") {
      node[key] = RULE_TEXTS_IN_ENGLISH.reduce(
        (text, [turkish, english]) => text.replace(turkish, english),
        value,
      );
    } else if (value && typeof value === "object") {
      translate(value as Record<string, unknown>);
    }
  }
}
