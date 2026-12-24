"use client";

import { useRouter } from "next/navigation";
import { useTranslations } from "next-intl";
import { HelpButton } from "@/features/help/components/HelpButton";
import { Modal } from "@/shared/components/ui/Modal";
import { useCreateProjectMutation } from "../api/useWorkspaceMutations";
import { buildProjectPath } from "../hooks/projectPath";
import type { Workspace } from "../types/workspace.types";
import { NamedSlugForm } from "./NamedSlugForm";

interface CreateProjectModalProps {
  workspace: Workspace;
  isOpen: boolean;
  onClose: () => void;
}

/** New project in a workspace; on success the app opens it. */
export function CreateProjectModal({ workspace, isOpen, onClose }: CreateProjectModalProps) {
  const t = useTranslations("workspaces.createProject");
  const router = useRouter();
  const createProject = useCreateProjectMutation();

  return (
    <Modal
      isOpen={isOpen}
      onClose={onClose}
      title={t("title")}
      help={<HelpButton topic="project-create" />}
      description={t("description", { workspace: workspace.name })}
      size="md"
    >
      <NamedSlugForm
        copy={{
          nameLabel: t("name"),
          namePlaceholder: t("namePlaceholder"),
          slugLabel: t("slug"),
          slugHint: (slug) => t("slugHint", { path: `/w/${workspace.slug}/p/${slug}` }),
          submit: t("submit"),
          errors: { QUOTA_EXCEEDED: t("errors.QUOTA_EXCEEDED") },
        }}
        onCancel={onClose}
        onSubmit={async (values) => {
          const project = await createProject.mutateAsync({
            workspaceId: workspace.id,
            input: values,
          });
          onClose();
          router.push(buildProjectPath(workspace.slug, project.slug, "/dashboard"));
        }}
      />
    </Modal>
  );
}
