"use client";

import { useEffect } from "react";
import Link from "next/link";
import { useRouter } from "next/navigation";
import { useTranslations } from "next-intl";
import { FolderKanban, Settings } from "lucide-react";
import { PageHeader } from "@/shared/components/layout/PageHeader";
import { getLastUsedProject } from "../hooks/lastProject";
import { buildProjectPath } from "../hooks/projectPath";
import { canManageWorkspace } from "../lib/roles";
import { useSettingsWorkspace } from "../providers/WorkspaceSettingsProvider";

/**
 * `/w/{workspace}`: where someone lands who has joined a workspace (an accepted invitation) or
 * switches to one. With a project it opens that project (the last used one here, else the first);
 * without one it says so and what to do (ask an administrator), instead of an error or a redirect
 * loop. Inside the settings provider, so a workspace the person is not in looks like any unknown one.
 */
export function WorkspaceHome() {
  const t = useTranslations("members.home");
  const router = useRouter();
  const workspace = useSettingsWorkspace();
  const last = getLastUsedProject();
  const project =
    (last?.workspaceSlug === workspace.slug &&
      workspace.projects.find((candidate) => candidate.slug === last.projectSlug)) ||
    workspace.projects[0];
  const target = project ? buildProjectPath(workspace.slug, project.slug, "/dashboard") : null;

  useEffect(() => {
    if (target) router.replace(target);
  }, [target, router]);

  if (target) {
    return (
      <div role="status" className="flex items-center gap-3 p-6">
        <span className="spinner w-5 h-5 text-text-muted" aria-hidden="true" />
        <span className="small t3">{t("redirecting")}</span>
      </div>
    );
  }

  const manages = canManageWorkspace(workspace.role);
  return (
    <>
      <PageHeader title={t("title", { workspace: workspace.name })} />
      <div className="card empty max-w-lg">
        <FolderKanban size={20} className="t3" aria-hidden="true" />
        <h2 className="h2 text-text-primary">{t("noProjectsTitle")}</h2>
        <p className="small t2">
          {manages
            ? t("noProjectsManager")
            : t("noProjectsDescription", { workspace: workspace.name })}
        </p>
        <Link
          href={`/w/${encodeURIComponent(workspace.slug)}/settings${manages ? "/projects" : ""}`}
          className="btn btn-sm mt-3"
        >
          <Settings size={14} aria-hidden="true" />
          {t("openSettings")}
        </Link>
      </div>
    </>
  );
}
