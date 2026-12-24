import { getLocale } from "next-intl/server";
import type { Locale } from "@/i18n/config";
import type { Messages } from "@/messages";

const HELP_LOADERS: Record<Locale, () => Promise<{ default: { help: Messages["help"] } }>> = {
  tr: () => import("@/messages/tr/help.json"),
  en: () => import("@/messages/en/help.json"),
};

/** Loads only the `help` namespace for the active request locale on the server. */
export async function getHelpMessages(): Promise<Messages["help"]> {
  const locale = await getLocale();
  return (await HELP_LOADERS[locale]()).default.help;
}
