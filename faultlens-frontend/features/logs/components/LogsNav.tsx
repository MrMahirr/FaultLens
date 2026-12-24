"use client";

import Link from "next/link";
import { usePathname } from "next/navigation";
import { useTranslations } from "next-intl";
import { Layers, ScrollText } from "lucide-react";
import { stripProjectPrefix, useProjectPath } from "@/features/workspaces/hooks/useProject";

/** Switches between the entry list (/logs) and the error groups (/logs/groups). */
export function LogsNav() {
  const t = useTranslations("logs.nav");
  const pathname = usePathname() ?? "";
  const projectPath = useProjectPath();
  const { sectionPath } = stripProjectPrefix(pathname);
  const onGroups = sectionPath.startsWith("/logs/groups");

  return (
    <nav aria-label={t("label")} className="tabs">
      <Link
        href={projectPath("/logs")}
        className="tab"
        aria-current={onGroups ? undefined : "page"}
      >
        <ScrollText size={14} aria-hidden="true" />
        {t("entries")}
      </Link>
      <Link
        href={projectPath("/logs/groups")}
        className="tab"
        aria-current={onGroups ? "page" : undefined}
      >
        <Layers size={14} aria-hidden="true" />
        {t("groups")}
      </Link>
    </nav>
  );
}
