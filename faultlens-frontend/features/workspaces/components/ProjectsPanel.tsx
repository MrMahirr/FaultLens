"use client";

import { useId, useState } from "react";
import Link from "next/link";
import { useTranslations } from "next-intl";
import { ArrowUpRight, FolderKanban, Pencil, Plus, Trash2 } from "lucide-react";
import { Button } from "@/shared/components/ui/Button";
import { EmptyState } from "@/shared/components/feedback/EmptyState";
import { useMotionAllowed } from "@/shared/hooks/useMotionAllowed";
import { cn } from "@/shared/lib/utils";
import { buildProjectPath } from "../hooks/projectPath";
import { canManageWorkspace } from "../lib/roles";
import type { Workspace, WorkspaceProject } from "../types/workspace.types";
import { CreateProjectModal } from "./CreateProjectModal";
import { DeleteProjectDialog } from "./DeleteProjectDialog";
import { EditProjectModal } from "./EditProjectModal";

/**
 * The projects of a workspace for its owners and admins: open, rename, delete, create. The last
 * project cannot be deleted (a workspace always has one), so its delete button says why it is off.
 */
export function ProjectsPanel({ workspace }: { workspace: Workspace }) {
  const t = useTranslations("workspaces.settings.projects");
  const tRoles = useTranslations("workspaces.projectRoles");
  const motionAllowed = useMotionAllowed();
  const manage = canManageWorkspace(workspace.role);
  const [creating, setCreating] = useState(false);
  const [editing, setEditing] = useState<WorkspaceProject | null>(null);
  const [deleting, setDeleting] = useState<WorkspaceProject | null>(null);
  const onlyOne = workspace.projects.length <= 1;
  const lastNoteId = useId();

  return (
    <section className="card" aria-labelledby="ws-projects-title">
      <div className="panel-h">
        <h2 id="ws-projects-title" className="h3 row">
          <span className="t3 inline-flex" aria-hidden="true">
            <FolderKanban size={15} />
          </span>
          {t("title")}
        </h2>
        {manage && (
          <Button
            size="sm"
            icon={<Plus size={14} aria-hidden="true" />}
            onClick={() => setCreating(true)}
          >
            {t("create")}
          </Button>
        )}
      </div>

      {!manage && (
        <p className="banner c-info xs m-4 mb-0" role="note">
          {t("readOnly")}
        </p>
      )}

      {workspace.projects.length === 0 ? (
        <EmptyState
          icon={<FolderKanban size={18} />}
          title={t("emptyTitle")}
          description={t("emptyDescription")}
          action={manage ? { label: t("create"), onClick: () => setCreating(true) } : undefined}
        />
      ) : (
        <ul className="m-0 p-0 list-none divide-y divide-border-default">
          {workspace.projects.map((project, index) => (
            <li
              key={project.id}
              className={cn("row px-4 py-3 gap-3", motionAllowed && "in")}
              style={motionAllowed ? { animationDelay: `${index * 30}ms` } : undefined}
            >
              <div className="min-w-0 flex-1">
                <p className="small font-medium truncate">{project.name}</p>
                <p className="mono xs t3 truncate">{project.slug}</p>
              </div>
              <span className="badge mono ol hidden sm:inline-flex">{tRoles(project.role)}</span>

              <Link
                href={buildProjectPath(workspace.slug, project.slug, "/dashboard")}
                className="btn btn-ghost btn-sm btn-icon"
                aria-label={t("open", { name: project.name })}
              >
                <ArrowUpRight size={15} aria-hidden="true" />
              </Link>
              {manage && (
                <>
                  <button
                    type="button"
                    className="btn btn-ghost btn-sm btn-icon"
                    aria-label={t("edit", { name: project.name })}
                    onClick={() => setEditing(project)}
                  >
                    <Pencil size={14} aria-hidden="true" />
                  </button>
                  <button
                    type="button"
                    aria-label={t("delete", { name: project.name })}
                    aria-disabled={onlyOne || undefined}
                    aria-describedby={onlyOne ? lastNoteId : undefined}
                    className={cn(
                      "btn btn-ghost btn-sm btn-icon",
                      onlyOne && "opacity-40 cursor-not-allowed",
                    )}
                    onClick={() => !onlyOne && setDeleting(project)}
                  >
                    <Trash2 size={14} aria-hidden="true" />
                  </button>
                </>
              )}
            </li>
          ))}
        </ul>
      )}

      {/* Present exactly while the delete button is off: the button points at it. */}
      {manage && onlyOne && workspace.projects.length === 1 && (
        <p id={lastNoteId} className="xs t3 px-4 py-3 border-t border-border-default">
          {t("lastProjectNote")}
        </p>
      )}

      <CreateProjectModal
        workspace={workspace}
        isOpen={creating}
        onClose={() => setCreating(false)}
      />
      <EditProjectModal workspace={workspace} project={editing} onClose={() => setEditing(null)} />
      <DeleteProjectDialog project={deleting} onClose={() => setDeleting(null)} />
    </section>
  );
}
