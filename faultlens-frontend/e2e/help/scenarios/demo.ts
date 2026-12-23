import type { Locale } from "../../../i18n/config";
import type { FaultLensApi, ProvisionedUser } from "../../helpers/api";

/** Invented names only: nothing on screen belongs to a real person or system. */
const DEMO: Record<Locale, { workspace: string; project: string }> = {
  tr: { workspace: "Demo Mağaza", project: "Web Sitesi" },
  en: { workspace: "Demo Store", project: "Website" },
};

/** A fresh account whose workspace and project names read well on screen in `locale`. */
export async function createDemoUser(api: FaultLensApi, locale: Locale): Promise<ProvisionedUser> {
  const user = await api.registerAndVerifyUser({
    prefix: "demo",
    workspaceName: DEMO[locale].workspace,
    locale,
  });
  // The default project is named in Turkish for every language.
  const project = await api.renameProject(user.token, user.project.id, DEMO[locale].project);
  return { ...user, project };
}
