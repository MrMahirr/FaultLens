"use client";

import { useTranslations } from "next-intl";
import toast from "react-hot-toast";
import type { Workspace } from "@/features/workspaces/types/workspace.types";
import { useLeaveWorkspace } from "../hooks/useLeaveWorkspace";
import { ActionDialog } from "./ActionDialog";

interface LeaveWorkspaceDialogProps {
  workspace: Workspace;
  isOpen: boolean;
  onClose: () => void;
}

/** The confirmation of leaving a workspace: one place for the settings card and the member row. */
export function LeaveWorkspaceDialog({ workspace, isOpen, onClose }: LeaveWorkspaceDialogProps) {
  const t = useTranslations("members.leave");
  const leave = useLeaveWorkspace();

  return (
    <ActionDialog
      isOpen={isOpen}
      onClose={onClose}
      title={t("title", { workspace: workspace.name })}
      description={t("description")}
      confirmLabel={t("confirm")}
      onConfirm={async () => {
        await leave.mutateAsync(workspace);
        toast.success(t("done", { workspace: workspace.name }));
      }}
    />
  );
}
