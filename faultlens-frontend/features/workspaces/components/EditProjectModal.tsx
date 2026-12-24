"use client";

import { useTranslations } from "next-intl";
import { Modal } from "@/shared/components/ui/Modal";
import { useUpdateProjectMutation } from "../api/useWorkspaceMutations";
import type { Workspace, WorkspaceProject } from "../types/workspace.types";
import { NamedSlugForm } from "./NamedSlugForm";

interface EditProjectModalProps {
  workspace: Workspace;
  /** The project to edit; null keeps the modal closed. */
  project: WorkspaceProject | null;
  onClose: () => void;
}

/** Rename a project or change its slug (which changes every address inside it). */
export function EditProjectModal({ workspace, project, onClose }: EditProjectModalProps) {
  const t = useTranslations("workspaces.editProject");
  const update = useUpdateProjectMutation();

  return (
    <Modal isOpen={project !== null} onClose={onClose} title={t("title")} size="md">
      {project && (
        <NamedSlugForm
          key={project.id}
          initial={{ name: project.name, slug: project.slug }}
          copy={{
            nameLabel: t("name"),
            slugLabel: t("slug"),
            slugHint: (slug) => t("slugHint", { path: `/w/${workspace.slug}/p/${slug}` }),
            submit: t("save"),
            slugChangeWarning: t("slugChangeWarning"),
          }}
          onCancel={onClose}
          onSubmit={async (values) => {
            await update.mutateAsync({
              id: project.id,
              input: {
                ...(values.name !== project.name && { name: values.name }),
                ...(values.slug !== project.slug && { slug: values.slug }),
              },
            });
            onClose();
          }}
        />
      )}
    </Modal>
  );
}
