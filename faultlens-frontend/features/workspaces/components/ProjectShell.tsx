"use client";

import { use, type ReactNode } from "react";
import { AppShell, AuthGuard } from "@/shared/components/layout/AppShell";
import { ProjectProvider } from "@/features/workspaces/providers/ProjectProvider";
import { safeDecodeURIComponent } from "@/features/workspaces/hooks/projectPath";

/** Authenticated shell for project-scoped pages (`/w/{workspace}/p/{project}/...`). */
export function ProjectShell({
  params,
  children,
}: {
  params: Promise<{ workspace: string; project: string }>;
  children: ReactNode;
}) {
  const { workspace, project } = use(params);
  const workspaceSlug = safeDecodeURIComponent(workspace);
  const projectSlug = safeDecodeURIComponent(project);

  return (
    <AuthGuard>
      <ProjectProvider
        workspaceSlug={workspaceSlug}
        projectSlug={projectSlug}
        renderFallback={(content) => <AppShell>{content}</AppShell>}
      >
        <AppShell>{children}</AppShell>
      </ProjectProvider>
    </AuthGuard>
  );
}
