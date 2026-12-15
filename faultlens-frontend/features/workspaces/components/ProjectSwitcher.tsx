"use client";

import { useMemo, useState } from "react";
import Link from "next/link";
import { usePathname, useRouter } from "next/navigation";
import { useTranslations } from "next-intl";
import {
  Building2,
  ChevronsUpDown,
  FolderKanban,
  History,
  Plus,
  RefreshCw,
  Settings2,
  User,
} from "lucide-react";
import { useUserId } from "@/features/auth/hooks/useUserId";
import { useMotionAllowed } from "@/shared/hooks/useMotionAllowed";
import { cn } from "@/shared/lib/utils";
import { useActiveWorkspace } from "../hooks/useActiveWorkspace";
import { useWorkspaceList } from "../hooks/useWorkspaceList";
import { buildProjectPath, stripProjectPrefix } from "../hooks/projectPath";
import { getRecentProjects } from "../lib/recentProjects";
import { canManageWorkspace } from "../lib/roles";
import { useOptionalProject } from "../providers/ProjectProvider";
import { CreateProjectModal } from "./CreateProjectModal";
import { SwitcherPopover, type SwitcherOption } from "./SwitcherPopover";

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

const RECENT_PREFIX = "recent:";
const RECENT_SHOWN = 3;

function targetSectionForSwitch(pathname: string): string {
  const { workspaceSlug, sectionPath } = stripProjectPrefix(pathname);
  if (!workspaceSlug) return "/dashboard";
  if (PRESERVABLE_SECTIONS.has(sectionPath)) return sectionPath;
  if (sectionPath.startsWith("/logs/groups/")) return "/logs/groups";
  if (sectionPath.startsWith("/logs/")) return "/logs";
  return "/dashboard";
}

/**
 * Project switcher of the Topbar (Instrument): a searchable list of every project the user can
 * open, grouped by workspace (the current workspace first), with the last few used on top.
 * Workspace owners and admins also get "New project" and a link to manage them.
 */
export function ProjectSwitcher() {
  const t = useTranslations("workspaces");
  const tCommon = useTranslations("common");
  const router = useRouter();
  const pathname = usePathname() ?? "/dashboard";
  const active = useOptionalProject();
  const activeWorkspace = useActiveWorkspace();
  const { workspaces, isLoading, isError, refetch } = useWorkspaceList();
  const userId = useUserId();
  const motionAllowed = useMotionAllowed();
  const [creating, setCreating] = useState(false);

  const options = useMemo<SwitcherOption[]>(() => {
    const projectOptions: SwitcherOption[] = [];
    const ordered = [...workspaces].sort(
      (a, b) => Number(b.id === activeWorkspace?.id) - Number(a.id === activeWorkspace?.id),
    );
    for (const workspace of ordered) {
      for (const project of workspace.projects) {
        projectOptions.push({
          value: `${workspace.slug}/${project.slug}`,
          label: project.name,
          description: project.slug,
          group: workspace.name,
          icon:
            workspace.type === "PERSONAL" ? (
              <User size={13} aria-hidden="true" />
            ) : (
              <Building2 size={13} aria-hidden="true" />
            ),
          hint: t(`projectRoles.${project.role}`),
          keywords: `${workspace.name} ${workspace.slug}`,
        });
      }
    }

    const recent: SwitcherOption[] = [];
    for (const location of getRecentProjects(userId)) {
      if (recent.length === RECENT_SHOWN) break;
      const value = `${location.workspaceSlug}/${location.projectSlug}`;
      if (active && value === `${active.workspace.slug}/${active.project.slug}`) continue;
      const match = projectOptions.find((option) => option.value === value);
      if (match) {
        recent.push({
          ...match,
          value: `${RECENT_PREFIX}${value}`,
          group: t("switcherRecent"),
          icon: <History size={13} aria-hidden="true" />,
          onlyWithoutQuery: true,
        });
      }
    }
    return [...recent, ...projectOptions];
    // The recent list is read when the options are built; it changes with the active project.
  }, [workspaces, activeWorkspace?.id, active, userId, t]);

  if (isLoading && !active) {
    return (
      <span className="skel inline-block h-7 w-36 rounded-md" role="status">
        <span className="sr">{tCommon("loading")}</span>
      </span>
    );
  }

  if (isError && options.length === 0) {
    return (
      <button
        type="button"
        onClick={refetch}
        className="btn btn-ghost btn-sm gap-1.5 text-text-muted"
        aria-label={t("switcherRetry")}
        title={t("switcherError")}
      >
        <RefreshCw size={13} aria-hidden="true" />
        <span className="xs">{t("switcherError")}</span>
      </button>
    );
  }

  if (options.length === 0) {
    return (
      <span className="badge ol xs t3" aria-label={t("switcherEmpty")}>
        <FolderKanban size={12} aria-hidden="true" />
        {t("switcherEmpty")}
      </span>
    );
  }

  const handleSelect = (value: string) => {
    const [workspaceSlug, projectSlug] = value.replace(RECENT_PREFIX, "").split("/");
    if (!workspaceSlug || !projectSlug) return;
    if (active && active.workspace.slug === workspaceSlug && active.project.slug === projectSlug) {
      return;
    }
    router.push(buildProjectPath(workspaceSlug, projectSlug, targetSectionForSwitch(pathname)));
  };

  const manageable = activeWorkspace && canManageWorkspace(activeWorkspace.role);

  return (
    <>
      <SwitcherPopover
        label={t("switcherLabel")}
        triggerPrefix={t("switcherPrefix")}
        triggerTitle={active?.project.name}
        searchPlaceholder={t("switcherSearch")}
        emptyLabel={t("switcherNoMatch")}
        resultsLabel={(count) => t("switcherResults", { count })}
        options={options}
        selectedValue={active ? `${active.workspace.slug}/${active.project.slug}` : undefined}
        onSelect={handleSelect}
        triggerClassName={cn(
          "btn btn-ghost btn-sm gap-1.5 max-w-[240px] border border-border-default bg-bg-secondary/60 px-2",
          motionAllowed && "transition-colors duration-150",
        )}
        triggerContent={
          <>
            <FolderKanban size={14} className="shrink-0 t3" aria-hidden="true" />
            {active ? (
              <span className="truncate small font-medium text-text-primary">
                {active.project.name}
              </span>
            ) : (
              <span className="truncate small t2">{t("switcherSelect")}</span>
            )}
            <ChevronsUpDown size={13} className="shrink-0 t3" aria-hidden="true" />
          </>
        }
        footer={
          manageable ? (
            <>
              <button type="button" className="menu-item" onClick={() => setCreating(true)}>
                <Plus size={14} className="t3" aria-hidden="true" />
                {t("newProject")}
              </button>
              <Link
                href={`/w/${encodeURIComponent(activeWorkspace.slug)}/settings/projects`}
                className="menu-item"
              >
                <Settings2 size={14} className="t3" aria-hidden="true" />
                {t("manageProjects")}
              </Link>
            </>
          ) : undefined
        }
      />

      {activeWorkspace && manageable && (
        <CreateProjectModal
          workspace={activeWorkspace}
          isOpen={creating}
          onClose={() => setCreating(false)}
        />
      )}
    </>
  );
}
