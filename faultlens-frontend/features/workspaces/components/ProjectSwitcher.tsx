"use client";

import { useMemo } from "react";
import { usePathname, useRouter } from "next/navigation";
import { useTranslations } from "next-intl";
import { Building2, ChevronsUpDown, FolderKanban, RefreshCw, User } from "lucide-react";
import { Dropdown, type DropdownItem } from "@/shared/components/ui/Dropdown";
import { useMotionAllowed } from "@/shared/hooks/useMotionAllowed";
import { cn } from "@/shared/lib/utils";
import { useWorkspacesQuery } from "../api/useWorkspacesQuery";
import { useOptionalProject, useWorkspacesListContext } from "../providers/ProjectProvider";
import { buildProjectPath, stripProjectPrefix } from "../hooks/projectPath";

/** Top-level project sections that are safe to preserve when switching projects. */
const PRESERVABLE_SECTIONS = new Set([
  "/dashboard",
  "/logs",
  "/logs/groups",
  "/analyses",
  "/sources",
  "/deployments",
  "/alarms",
]);

function targetSectionForSwitch(pathname: string): string {
  const { workspaceSlug, sectionPath } = stripProjectPrefix(pathname);
  if (!workspaceSlug) return "/dashboard";
  if (PRESERVABLE_SECTIONS.has(sectionPath)) return sectionPath;
  if (sectionPath.startsWith("/logs/groups/")) return "/logs/groups";
  if (sectionPath.startsWith("/logs/")) return "/logs";
  return "/dashboard";
}

/**
 * Compact workspace/project switcher rendered in the Topbar (Instrument design system).
 * Uses WorkspacesListContext when inside ProjectProvider (avoiding duplicate fetches across the
 * isolated project QueryClient) and falls back to useWorkspacesQuery on account pages like /settings.
 */
export function ProjectSwitcher() {
  const t = useTranslations("workspaces");
  const router = useRouter();
  const pathname = usePathname() ?? "/dashboard";
  const active = useOptionalProject();
  const listContext = useWorkspacesListContext();
  const fallbackQuery = useWorkspacesQuery({ enabled: listContext === null });
  const motionAllowed = useMotionAllowed();

  const isLoading = listContext ? listContext.isLoading : fallbackQuery.isLoading;
  const isError = listContext ? listContext.isError : fallbackQuery.isError;
  const retry = listContext ? listContext.refetch : () => void fallbackQuery.refetch();

  const items = useMemo<DropdownItem[]>(() => {
    const workspaces = listContext ? listContext.workspaces : (fallbackQuery.data ?? []);
    const result: DropdownItem[] = [];
    for (const workspace of workspaces) {
      const groupLabel = workspace.name;
      for (const project of workspace.projects) {
        result.push({
          value: `${workspace.slug}/${project.slug}`,
          label: project.name,
          group: groupLabel,
          icon:
            workspace.type === "PERSONAL" ? (
              <User size={13} aria-hidden="true" />
            ) : (
              <Building2 size={13} aria-hidden="true" />
            ),
          hint: project.role,
          checked:
            active !== null &&
            active.workspace.id === workspace.id &&
            active.project.id === project.id,
        });
      }
    }
    return result;
  }, [listContext, fallbackQuery.data, active]);

  if (isLoading && !active) {
    return (
      <span
        className="skel inline-block h-7 w-36 rounded-md"
        aria-label={t("loading")}
        role="status"
      />
    );
  }

  if (isError && items.length === 0) {
    return (
      <button
        type="button"
        onClick={retry}
        className="btn btn-ghost btn-sm gap-1.5 text-text-muted"
        aria-label={t("switcherRetry")}
        title={t("switcherError")}
      >
        <RefreshCw size={13} aria-hidden="true" />
        <span className="xs">{t("switcherError")}</span>
      </button>
    );
  }

  if (items.length === 0) {
    return (
      <span className="badge ol xs t3" aria-label={t("switcherEmpty")}>
        <FolderKanban size={12} aria-hidden="true" />
        {t("switcherEmpty")}
      </span>
    );
  }

  const handleSelect = (value: string) => {
    const [workspaceSlug, projectSlug] = value.split("/");
    if (!workspaceSlug || !projectSlug) return;
    if (active && active.workspace.slug === workspaceSlug && active.project.slug === projectSlug) {
      return;
    }
    const nextSection = targetSectionForSwitch(pathname);
    router.push(buildProjectPath(workspaceSlug, projectSlug, nextSection));
  };

  return (
    <Dropdown
      align="left"
      label={t("switcherLabel")}
      trigger={
        <button
          type="button"
          className={cn(
            "btn btn-ghost btn-sm gap-1.5 max-w-[240px] border border-border-default bg-bg-secondary/60 px-2",
            motionAllowed && "transition-colors duration-150",
          )}
          aria-label={t("switcherLabel")}
        >
          <FolderKanban size={14} className="shrink-0 t3" aria-hidden="true" />
          {active ? (
            <span className="truncate small">
              <span className="hidden sm:inline t3">{active.workspace.name}</span>
              <span className="hidden sm:inline t4 mx-1" aria-hidden="true">
                /
              </span>
              <span className="font-medium text-text-primary">{active.project.name}</span>
            </span>
          ) : (
            <span className="truncate small t2">{t("switcherSelect")}</span>
          )}
          <ChevronsUpDown size={13} className="shrink-0 t3 ml-0.5" aria-hidden="true" />
        </button>
      }
      items={items}
      onSelect={handleSelect}
    />
  );
}
