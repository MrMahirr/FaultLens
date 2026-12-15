"use client";

import { useRouter } from "next/navigation";
import { useTranslations } from "next-intl";
import { Modal } from "@/shared/components/ui/Modal";
import { useCreateWorkspaceMutation } from "../api/useWorkspaceMutations";
import { buildProjectPath } from "../hooks/projectPath";
import { NamedSlugForm } from "./NamedSlugForm";

interface CreateWorkspaceModalProps {
  isOpen: boolean;
  onClose: () => void;
}

/** New company workspace; its creator becomes the owner and it starts with a default project. */
export function CreateWorkspaceModal({ isOpen, onClose }: CreateWorkspaceModalProps) {
  const t = useTranslations("workspaces.createWorkspace");
  const router = useRouter();
  const createWorkspace = useCreateWorkspaceMutation();

  return (
    <Modal isOpen={isOpen} onClose={onClose} title={t("title")} description={t("description")}>
      <NamedSlugForm
        copy={{
          nameLabel: t("name"),
          namePlaceholder: t("namePlaceholder"),
          slugLabel: t("slug"),
          slugHint: (slug) => t("slugHint", { path: `/w/${slug}` }),
          submit: t("submit"),
        }}
        onCancel={onClose}
        onSubmit={async (values) => {
          const workspace = await createWorkspace.mutateAsync(values);
          onClose();
          const first = workspace.projects[0];
          router.push(
            first
              ? buildProjectPath(workspace.slug, first.slug, "/dashboard")
              : `/w/${encodeURIComponent(workspace.slug)}/settings`,
          );
        }}
      />
    </Modal>
  );
}
