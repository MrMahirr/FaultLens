"use client";

import Link from "next/link";
import { usePathname } from "next/navigation";
import { useTranslations } from "next-intl";
import { useSettingsWorkspace } from "../providers/WorkspaceSettingsProvider";

/** Sections of the workspace settings; members arrive with the invitations. */
const SECTIONS = [
  { id: "general", path: "" },
  { id: "projects", path: "/projects" },
] as const;

/** Tabs of the workspace settings: real routes, so every section has an address of its own. */
export function WorkspaceSettingsNav() {
  const t = useTranslations("workspaces.settings");
  const pathname = usePathname() ?? "";
  const workspace = useSettingsWorkspace();
  const base = `/w/${encodeURIComponent(workspace.slug)}/settings`;

  return (
    <nav className="tabs mb-6" aria-label={t("sections")}>
      {SECTIONS.map((section) => {
        const href = `${base}${section.path}`;
        const current = section.path === "" ? pathname === base : pathname.startsWith(href);
        return (
          <Link
            key={section.id}
            href={href}
            className="tab"
            aria-current={current ? "page" : undefined}
          >
            {t(`tabs.${section.id}`)}
            {section.id === "projects" && (
              <>
                <span className="n" aria-hidden="true">
                  {workspace.projects.length}
                </span>
                <span className="sr">
                  {t("projectCount", { count: workspace.projects.length })}
                </span>
              </>
            )}
          </Link>
        );
      })}
    </nav>
  );
}
