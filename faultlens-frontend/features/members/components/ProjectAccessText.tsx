"use client";

import { useTranslations } from "next-intl";
import type { WorkspaceProject, WorkspaceRole } from "@/features/workspaces/types/workspace.types";
import type { ProjectRoleAssignment } from "../types/member.types";

interface ProjectAccessTextProps {
  role: WorkspaceRole;
  projectRoles: ProjectRoleAssignment[];
  /** The workspace's projects, to name the ones the person holds. */
  projects: WorkspaceProject[];
}

/**
 * Which projects a member (or an invited person) reaches, in words: visible, so it does not hide in
 * a tooltip. Owners and admins reach all; a member only the ones listed, each with its role.
 */
export function ProjectAccessText({ role, projectRoles, projects }: ProjectAccessTextProps) {
  const t = useTranslations("members.list");
  const tProjectRoles = useTranslations("workspaces.projectRoles");

  if (role !== "MEMBER") return <>{t("accessAll")}</>;
  if (projectRoles.length === 0) return <>{t("accessNone")}</>;
  return (
    <>
      {projectRoles
        .map((entry) =>
          t("accessItem", {
            project:
              projects.find((project) => project.id === entry.projectId)?.name ??
              `#${entry.projectId}`,
            role: tProjectRoles(entry.role),
          }),
        )
        .join(", ")}
    </>
  );
}
