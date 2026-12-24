"use client";

import { useId, useRef, useState } from "react";
import { useTranslations } from "next-intl";
import toast from "react-hot-toast";
import { Modal } from "@/shared/components/ui/Modal";
import { Button } from "@/shared/components/ui/Button";
import { Input } from "@/shared/components/ui/Input";
import { useDeleteProjectMutation } from "../api/useWorkspaceMutations";
import { workspaceErrorCode, workspaceErrorMessage } from "../lib/errors";
import type { WorkspaceProject } from "../types/workspace.types";

interface DeleteProjectDialogProps {
  /** The project to delete; null keeps the dialog closed. */
  project: WorkspaceProject | null;
  onClose: () => void;
}

/**
 * Deleting a project, as the destructive-action ladder asks for a resource: the outcome in plain
 * words and the project's name typed back before the button works. The API checks the name too,
 * and refuses the last project of a workspace (LAST_PROJECT).
 */
export function DeleteProjectDialog({ project, onClose }: DeleteProjectDialogProps) {
  const t = useTranslations("workspaces.deleteProject");
  const tCommon = useTranslations("common");
  const deleteProject = useDeleteProjectMutation();
  const cancelRef = useRef<HTMLButtonElement>(null);
  const inputId = useId();
  const hintId = useId();
  // What was typed belongs to one project: another one (or a reopened dialog) starts clean.
  const [entry, setEntry] = useState<{ id: number; typed: string; problem?: string } | null>(null);
  const current = entry && entry.id === project?.id ? entry : null;
  const typed = current?.typed ?? "";
  const problem = current?.problem;
  const handleClose = () => {
    setEntry(null);
    onClose();
  };

  const confirmed = project !== null && typed.trim() === project.name;

  const handleDelete = async () => {
    if (!project || !confirmed) return;
    setEntry({ id: project.id, typed });
    try {
      await deleteProject.mutateAsync({ id: project.id, confirmName: typed.trim() });
      handleClose();
    } catch (error) {
      const code = workspaceErrorCode(error);
      const message = workspaceErrorMessage(
        error,
        {
          LAST_PROJECT: t("lastProject"),
          DEFAULT_PROJECT: t("defaultProject"),
          CONFIRMATION_MISMATCH: t("mismatch"),
        },
        t("failed"),
      );
      // A refusal belongs in the dialog (the user can read it); anything else is a toast.
      if (
        code === "LAST_PROJECT" ||
        code === "DEFAULT_PROJECT" ||
        code === "CONFIRMATION_MISMATCH"
      ) {
        setEntry({ id: project.id, typed, problem: message });
      } else {
        toast.error(message);
      }
    }
  };

  return (
    <Modal
      isOpen={project !== null}
      onClose={deleteProject.isPending ? () => {} : handleClose}
      title={t("title", { name: project?.name ?? "" })}
      description={t("consequence")}
      size="md"
      role="alertdialog"
      initialFocus={cancelRef}
      showCloseButton={false}
      footer={
        <>
          <Button
            ref={cancelRef}
            variant="secondary"
            onClick={handleClose}
            disabled={deleteProject.isPending}
          >
            {tCommon("cancel")}
          </Button>
          <Button
            variant="danger"
            solid
            disabled={!confirmed}
            aria-describedby={confirmed ? undefined : hintId}
            loading={deleteProject.isPending}
            onClick={handleDelete}
          >
            {t("confirm")}
          </Button>
        </>
      }
    >
      <form
        noValidate
        className="stack gap-4"
        onSubmit={(e) => {
          e.preventDefault();
          void handleDelete();
        }}
      >
        <ul className="small t2 stack gap-1 list-disc pl-5">
          <li>{t("effectGone")}</li>
          <li>{t("effectSources")}</li>
          <li>{t("effectKeys")}</li>
        </ul>
        <p id={hintId} className="sr">
          {t("typeNameHint")}
        </p>
        <Input
          id={inputId}
          label={t("typeName", { name: project?.name ?? "" })}
          value={typed}
          onChange={(e) => {
            if (project) setEntry({ id: project.id, typed: e.target.value });
          }}
          error={problem}
          autoComplete="off"
          spellCheck={false}
        />
      </form>
    </Modal>
  );
}
