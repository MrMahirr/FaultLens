import type { Locale } from "../../../i18n/config";
import type { FaultLensApi, ProvisionedUser } from "../../helpers/api";

/** Invented names only: nothing on screen belongs to a real person or system. */
const DEMO: Record<Locale, { workspace: string; project: string }> = {
  tr: { workspace: "Demo Mağaza", project: "Web Sitesi" },
  en: { workspace: "Demo Store", project: "Website" },
};

export interface DemoUserOptions {
  /** Start of the username and of the address. */
  prefix?: string;
  accountType?: "PERSONAL" | "COMPANY";
  /** Set where the address is visible on screen. */
  emailDomain?: string;
}

/** A fresh account whose workspace and project names read well on screen in `locale`. */
export async function createDemoUser(
  api: FaultLensApi,
  locale: Locale,
  { prefix = "demo", accountType, emailDomain }: DemoUserOptions = {},
): Promise<ProvisionedUser> {
  const user = await api.registerAndVerifyUser({
    prefix,
    accountType,
    emailDomain,
    workspaceName: DEMO[locale].workspace,
    locale,
  });
  // The default project is named in Turkish for every language.
  const project = await api.renameProject(user.token, user.project.id, DEMO[locale].project);
  const projects = user.workspace.projects.map((p) => (p.id === project.id ? project : p));
  return { ...user, project, workspace: { ...user.workspace, projects } };
}
