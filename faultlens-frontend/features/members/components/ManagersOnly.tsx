"use client";

import { useEffect, type ReactNode } from "react";
import { useRouter } from "next/navigation";
import { useTranslations } from "next-intl";
import { canManageWorkspace } from "@/features/workspaces/lib/roles";
import type { Workspace } from "@/features/workspaces/types/workspace.types";

/**
 * Members and invitations are for owners and admins. A plain member who opens the address anyway
 * is sent to the general settings: no permission screen, no request that would only fail, no error
 * flash (the children, which would fetch, are never rendered for them).
 */
export function ManagersOnly({
  workspace,
  children,
}: {
  workspace: Workspace;
  children: ReactNode;
}) {
  const t = useTranslations("members.page");
  const router = useRouter();
  const allowed = canManageWorkspace(workspace.role);

  useEffect(() => {
    if (!allowed) router.replace(`/w/${encodeURIComponent(workspace.slug)}/settings`);
  }, [allowed, router, workspace.slug]);

  if (!allowed) {
    return (
      <div className="stack gap-4" role="status" aria-busy="true">
        <span className="sr">{t("redirecting")}</span>
        <div className="skel h-8 w-56" aria-hidden="true" />
        <div className="skel h-48" aria-hidden="true" />
      </div>
    );
  }
  return <>{children}</>;
}
