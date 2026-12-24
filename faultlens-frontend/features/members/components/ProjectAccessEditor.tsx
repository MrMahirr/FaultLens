"use client";

import { useId } from "react";
import { useTranslations } from "next-intl";
import { Info } from "lucide-react";
import type { WorkspaceProject, WorkspaceRole } from "@/features/workspaces/types/workspace.types";
import type { MemberProjectRole, ProjectRoleAssignment } from "../types/member.types";

type Level = MemberProjectRole | "NONE";

interface ProjectAccessEditorProps {
  /** The live projects of the workspace. */
  projects: WorkspaceProject[];
  value: ProjectRoleAssignment[];
  onChange: (next: ProjectRoleAssignment[]) => void;
  /** The workspace role being chosen: admins and owners reach every project, so nothing is chosen. */
  role: WorkspaceRole;
  disabled?: boolean;
}

const LEVELS: Level[] = ["NONE", "VIEWER", "EDITOR"];

function levelOf(value: ProjectRoleAssignment[], projectId: number): Level {
  return value.find((entry) => entry.projectId === projectId)?.role ?? "NONE";
}

/**
 * What a person may open: per project none, viewer or editor. For an admin or owner it explains that
 * they reach every project and switches the choice off. One editor for staff accounts,
 * invitations and the edit form of a member. It only builds the list; the API checks it.
 */
export function ProjectAccessEditor({
  projects,
  value,
  onChange,
  role,
  disabled = false,
}: ProjectAccessEditorProps) {
  const t = useTranslations("members.access");
  const tRoles = useTranslations("workspaces.projectRoles");
  const noteId = useId();
  const helpId = useId();
  const reachesEverything = role !== "MEMBER";

  const setLevel = (projectId: number, level: Level) => {
    const others = value.filter((entry) => entry.projectId !== projectId);
    onChange(level === "NONE" ? others : [...others, { projectId, role: level }]);
  };

  return (
    <fieldset
      className="stack gap-2 min-w-0 border-0 p-0 m-0"
      disabled={disabled}
      aria-describedby={reachesEverything ? noteId : helpId}
    >
      <legend className="label">{t("legend")}</legend>

      {reachesEverything ? (
        <p id={noteId} className="banner c-info xs">
          <Info size={14} aria-hidden="true" />
          <span>{t("adminNote")}</span>
        </p>
      ) : (
        <p id={helpId} className="xs t3">
          {t("hint")} {t("roleHelp")}
        </p>
      )}

      {projects.length === 0 ? (
        <p className="small t3">{t("noProjects")}</p>
      ) : (
        <ul className="m-0 p-0 list-none rounded-md border border-border-default divide-y divide-border-default">
          {projects.map((project) => {
            const level = levelOf(value, project.id);
            return (
              <li key={project.id} className="row gap-3 px-3 py-2 flex-nowrap">
                <div className="min-w-0 flex-1">
                  <p className="small font-medium truncate">{project.name}</p>
                  <p className="mono xs t3 truncate">{project.slug}</p>
                </div>
                {reachesEverything ? (
                  <span className="badge mono ol shrink-0">{t("full")}</span>
                ) : (
                  <select
                    className="input w-auto h-[30px] shrink-0"
                    aria-label={t("rowLabel", { project: project.name })}
                    value={level}
                    onChange={(e) => setLevel(project.id, e.target.value as Level)}
                  >
                    {LEVELS.map((option) => (
                      <option key={option} value={option}>
                        {option === "NONE" ? t("none") : tRoles(option)}
                      </option>
                    ))}
                  </select>
                )}
              </li>
            );
          })}
        </ul>
      )}
    </fieldset>
  );
}
