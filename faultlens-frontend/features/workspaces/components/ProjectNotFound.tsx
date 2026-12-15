"use client";

import Link from "next/link";
import { useTranslations } from "next-intl";
import { ShieldAlert, ArrowRight, Settings } from "lucide-react";
import { findFirstAccessibleProject } from "../hooks/lastProject";
import { buildProjectPath } from "../hooks/projectPath";
import type { Workspace } from "../types/workspace.types";

interface ProjectNotFoundProps {
  workspaces?: Workspace[];
}

/**
 * Shown when a workspace or project slug does not exist OR the caller has no membership.
 * Deliberately uses the exact same copy and layout in both cases so project existence cannot
 * be probed through the UI.
 */
export function ProjectNotFound({ workspaces = [] }: ProjectNotFoundProps) {
  const t = useTranslations("workspaces");
  const fallback = findFirstAccessibleProject(workspaces);

  return (
    <div className="min-h-[60vh] grid place-items-center p-6">
      <div className="card empty max-w-md w-full" role="alert">
        <ShieldAlert size={20} className="t3" aria-hidden="true" />
        <p className="mono xs t3">404</p>
        <h1 className="h2 text-text-primary">{t("notFoundTitle")}</h1>
        <p className="small t2">{t("notFoundDescription")}</p>
        <div className="row justify-center gap-2 mt-3">
          {fallback ? (
            <Link
              href={buildProjectPath(fallback.workspaceSlug, fallback.projectSlug, "/dashboard")}
              className="btn btn-primary btn-sm"
            >
              {t("goToDefaultProject")}
              <ArrowRight size={14} aria-hidden="true" />
            </Link>
          ) : (
            <Link href="/settings" className="btn btn-sm">
              <Settings size={14} aria-hidden="true" />
              {t("goToSettings")}
            </Link>
          )}
        </div>
      </div>
    </div>
  );
}
