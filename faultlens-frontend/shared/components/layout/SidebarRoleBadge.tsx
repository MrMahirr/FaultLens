"use client";

import { useTranslations } from "next-intl";
import { useRole } from "@/features/auth/hooks/useCan";
import { useActiveWorkspace } from "@/features/workspaces/hooks/useActiveWorkspace";
import { useOptionalProject } from "@/features/workspaces/providers/ProjectProvider";

const PROJECT_ROLES = ["ADMIN", "EDITOR", "VIEWER"] as const;

function isProjectRole(role: unknown): role is (typeof PROJECT_ROLES)[number] {
  return typeof role === "string" && (PROJECT_ROLES as readonly string[]).includes(role);
}

/**
 * The caller's role as a translated label. A workspace owner is shown by the workspace role
 * ("Sahip"/"Owner") rather than the effective project role, which would read "ADMIN" for them.
 * Nothing is rendered when no known role applies (never a raw enum or a missing-key path).
 */
export function SidebarRoleBadge() {
  const t = useTranslations("workspaces");
  const globalRole = useRole();
  const project = useOptionalProject();
  const workspace = useActiveWorkspace();

  const projectRole = project ? project.role : globalRole;
  let label: string | null = null;
  if (workspace?.role === "OWNER") {
    label = t("roles.OWNER");
  } else if (isProjectRole(projectRole)) {
    label = t(`projectRoles.${projectRole}`);
  }
  if (!label) return null;
  return <span className="badge mono ol">{label}</span>;
}
