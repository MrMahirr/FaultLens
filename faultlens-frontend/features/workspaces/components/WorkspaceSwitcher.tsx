"use client";

import { useMemo, useState } from "react";
import { usePathname, useRouter } from "next/navigation";
import { useTranslations } from "next-intl";
import { Building2, ChevronsUpDown, Plus, User } from "lucide-react";
import { usePlatformAdmin } from "@/features/auth/hooks/usePlatformAdmin";
import { useMotionAllowed } from "@/shared/hooks/useMotionAllowed";
import { cn } from "@/shared/lib/utils";
import { useActiveWorkspace } from "../hooks/useActiveWorkspace";
import { getLastUsedProject } from "../hooks/lastProject";
import { buildProjectPath, workspaceSlugFromPath } from "../hooks/projectPath";
import { useWorkspaceList } from "../hooks/useWorkspaceList";
import type { Workspace } from "../types/workspace.types";
import { CreateWorkspaceModal } from "./CreateWorkspaceModal";
import { SwitcherPopover, type SwitcherOption } from "./SwitcherPopover";

/** Where choosing a workspace leads: the project last used in it, else its first project. */
function destinationIn(workspace: Workspace, onSettingsPage: boolean): string {
  const home = `/w/${encodeURIComponent(workspace.slug)}`;
  if (onSettingsPage) return `${home}/settings`;
  // No project to open (a member not given one yet): the workspace's own page explains it.
  if (workspace.projects.length === 0) return home;
  const last = getLastUsedProject();
  const project =
    (last?.workspaceSlug === workspace.slug &&
      workspace.projects.find((candidate) => candidate.slug === last.projectSlug)) ||
    workspace.projects[0];
  return buildProjectPath(workspace.slug, project.slug, "/dashboard");
}

/**
 * Workspace switcher of the Topbar (Instrument): the user's workspaces with their role, a search
 * box, and "Create workspace". Choosing one opens the project last used there; from a workspace
 * settings page it stays on the settings.
 */
export function WorkspaceSwitcher() {
  const t = useTranslations("workspaces");
  const tCommon = useTranslations("common");
  const router = useRouter();
  const pathname = usePathname() ?? "";
  const active = useActiveWorkspace();
  const { workspaces, isLoading } = useWorkspaceList();
  const motionAllowed = useMotionAllowed();
  const [creating, setCreating] = useState(false);
  // Creating workspaces is for platform administrators until quotas arrive (P11 / 22).
  const canCreate = usePlatformAdmin();
  const onSettingsPage = /^\/w\/[^/]+\/settings(\/|$)/.test(pathname);

  const options = useMemo<SwitcherOption[]>(
    () =>
      workspaces.map((workspace) => ({
        value: workspace.slug,
        label: workspace.name,
        description: workspace.slug,
        icon:
          workspace.type === "PERSONAL" ? (
            <User size={13} aria-hidden="true" />
          ) : (
            <Building2 size={13} aria-hidden="true" />
          ),
        hint: t(`roles.${workspace.role}`),
      })),
    [workspaces, t],
  );

  if (isLoading && !active) {
    return (
      <span className="skel inline-block h-7 w-9 md:w-28 rounded-md" role="status">
        <span className="sr">{tCommon("loading")}</span>
      </span>
    );
  }

  const handleSelect = (slug: string) => {
    const workspace = workspaces.find((candidate) => candidate.slug === slug);
    if (!workspace || workspace.slug === (active?.slug ?? workspaceSlugFromPath(pathname))) return;
    router.push(destinationIn(workspace, onSettingsPage));
  };

  return (
    <>
      <SwitcherPopover
        label={t("workspaceSwitcherLabel")}
        triggerPrefix={t("workspacePrefix")}
        triggerTitle={active?.name}
        searchPlaceholder={t("workspaceSearch")}
        emptyLabel={t("switcherNoMatch")}
        resultsLabel={(count) => t("workspaceResults", { count })}
        options={options}
        selectedValue={active?.slug}
        onSelect={handleSelect}
        triggerClassName={cn(
          "btn btn-ghost btn-sm gap-1.5 max-w-[180px] px-2 max-md:px-1.5",
          motionAllowed && "transition-colors duration-150",
        )}
        triggerContent={
          <>
            {active?.type === "PERSONAL" ? (
              <User size={14} className="shrink-0 t3" aria-hidden="true" />
            ) : (
              <Building2 size={14} className="shrink-0 t3" aria-hidden="true" />
            )}
            {/* Below md only the icon shows; the name stays in the accessible name. */}
            <span className="truncate small t2 max-md:sr-only">
              {active?.name ?? t("workspaceSelect")}
            </span>
            <ChevronsUpDown size={13} className="shrink-0 t3" aria-hidden="true" />
          </>
        }
        footer={
          canCreate ? (
            <button type="button" className="menu-item" onClick={() => setCreating(true)}>
              <Plus size={14} className="t3" aria-hidden="true" />
              {t("newWorkspace")}
            </button>
          ) : undefined
        }
      />
      {canCreate && <CreateWorkspaceModal isOpen={creating} onClose={() => setCreating(false)} />}
    </>
  );
}
