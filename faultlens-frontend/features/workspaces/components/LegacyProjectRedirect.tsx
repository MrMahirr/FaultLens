"use client";

import { Suspense, useEffect } from "react";
import Link from "next/link";
import { usePathname, useRouter, useSearchParams } from "next/navigation";
import { useTranslations } from "next-intl";
import { FolderKanban, Settings } from "lucide-react";
import { ErrorState } from "@/shared/components/feedback/ErrorState";
import { useWorkspacesQuery } from "../api/useWorkspacesQuery";
import { resolveRedirectProject } from "../hooks/lastProject";
import { buildProjectPath } from "../hooks/projectPath";
import type { ProjectRole } from "../types/workspace.types";

interface LegacyProjectRedirectProps {
  /**
   * Project-relative destination (e.g. `/api-keys`) for a moved page whose old address is not a
   * project path. Without it the current pathname and query are carried over.
   */
  to?: string;
  /** Prefer a project where the user holds this role (a page only that role can use). */
  preferRole?: ProjectRole;
}

function LegacyProjectRedirectInner({ to, preferRole }: LegacyProjectRedirectProps) {
  const t = useTranslations("workspaces");
  const router = useRouter();
  const pathname = usePathname() ?? "/dashboard";
  const searchParams = useSearchParams();
  const search = searchParams?.toString() ?? "";
  const { data: workspaces, isLoading, isError, refetch } = useWorkspacesQuery();

  const target = workspaces ? resolveRedirectProject(workspaces, { preferRole }) : null;

  useEffect(() => {
    if (!target) return;
    const basePath = buildProjectPath(target.workspaceSlug, target.projectSlug, to ?? pathname);
    router.replace(to === undefined && search ? `${basePath}?${search}` : basePath);
  }, [target, pathname, search, to, router]);

  if (isLoading || target) {
    return (
      <div className="min-h-screen bg-bg-primary flex items-center justify-center" role="status">
        <span className="spinner w-6 h-6 text-text-muted" aria-hidden="true" />
        <span className="sr">{target ? t("redirecting") : t("loading")}</span>
      </div>
    );
  }

  if (isError) {
    return (
      <main className="min-h-screen bg-bg-primary grid place-items-center p-6">
        <ErrorState
          title={t("loadErrorTitle")}
          description={t("loadErrorDescription")}
          onRetry={() => void refetch()}
        />
      </main>
    );
  }

  return (
    <main className="min-h-screen bg-bg-primary grid place-items-center p-6">
      <div className="card empty max-w-md w-full">
        <FolderKanban size={20} className="t3" aria-hidden="true" />
        <h1 className="h2 text-text-primary">{t("noProjectsTitle")}</h1>
        <p className="small t2">{t("noProjectsDescription")}</p>
        <Link
          href={workspaces?.[0] ? `/w/${encodeURIComponent(workspaces[0].slug)}` : "/account"}
          className="btn btn-sm mt-3"
        >
          <Settings size={14} aria-hidden="true" />
          {workspaces?.[0] ? t("openWorkspace") : t("goToAccount")}
        </Link>
      </div>
    </main>
  );
}

/**
 * Redirects legacy unprefixed project addresses (`/dashboard`, `/logs/12`, `/sources`, …)
 * to `/w/{workspace}/p/{project}{path}{?query}` using the tab's last used project or the
 * first accessible project from `GET /api/v1/workspaces`. `to` redirects a moved page
 * (`/settings?tab=apiKeys` → `/api-keys`) instead, with `preferRole` choosing a project the
 * user can use it in.
 */
export function LegacyProjectRedirect({ to, preferRole }: LegacyProjectRedirectProps) {
  return (
    <Suspense>
      <LegacyProjectRedirectInner to={to} preferRole={preferRole} />
    </Suspense>
  );
}
