"use client";

import Link from "next/link";
import { usePathname } from "next/navigation";
import { useTranslations } from "next-intl";
import { canManageWorkspace } from "../lib/roles";
import { useSettingsWorkspace } from "../providers/WorkspaceSettingsProvider";

/** Sections of the workspace settings; members and invitations are for owners and admins only. */
const SECTIONS = [
  { id: "general", path: "", managersOnly: false },
  { id: "projects", path: "/projects", managersOnly: false },
  { id: "members", path: "/members", managersOnly: true },
  { id: "invitations", path: "/invitations", managersOnly: true },
] as const;

export type SettingsSectionId = (typeof SECTIONS)[number]["id"];

/**
 * Tabs of the workspace settings: real routes, so every section has an address of its own. Counts
 * of sections this feature does not own (members, invitations) come in from outside.
 */
export function WorkspaceSettingsNav({
  counts: extraCounts,
}: {
  counts?: Partial<Record<SettingsSectionId, number | undefined>>;
}) {
  const t = useTranslations("workspaces.settings");
  const pathname = usePathname() ?? "";
  const workspace = useSettingsWorkspace();
  const base = `/w/${encodeURIComponent(workspace.slug)}/settings`;
  const manage = canManageWorkspace(workspace.role);
  const counts = { projects: workspace.projects.length, ...extraCounts };
  /** What the number beside a tab means, for a screen reader (the figure itself is hidden). */
  const countText = (id: SettingsSectionId, count: number): string => {
    if (id === "projects") return t("projectCount", { count });
    if (id === "members") return t("memberCount", { count });
    if (id === "invitations") return t("invitationCount", { count });
    return "";
  };

  return (
    <nav className="tabs mb-6" aria-label={t("sections")}>
      {SECTIONS.filter((section) => manage || !section.managersOnly).map((section) => {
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
            {counts[section.id] !== undefined && (
              <>
                <span className="n" aria-hidden="true">
                  {counts[section.id]}
                </span>
                <span className="sr">{countText(section.id, counts[section.id] ?? 0)}</span>
              </>
            )}
          </Link>
        );
      })}
    </nav>
  );
}
