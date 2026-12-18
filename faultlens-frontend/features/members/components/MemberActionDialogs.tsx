"use client";

import { useTranslations } from "next-intl";
import toast from "react-hot-toast";
import type { Workspace } from "@/features/workspaces/types/workspace.types";
import { useRemoveMemberMutation, useTransferOwnershipMutation } from "../api/useMembers";
import type { WorkspaceMember } from "../types/member.types";
import { ActionDialog } from "./ActionDialog";
import { LeaveWorkspaceDialog } from "./LeaveWorkspaceDialog";
import { EditMemberModal } from "./EditMemberModal";
import type { MemberAction } from "./MemberRowMenu";
import { ResetPasswordModal } from "./ResetPasswordModal";

export interface PendingMemberAction {
  kind: MemberAction;
  member: WorkspaceMember;
}

interface MemberActionDialogsProps {
  workspace: Workspace;
  /** The action the caller chose in a row's menu; null while none is open. */
  action: PendingMemberAction | null;
  onClose: () => void;
}

/** The dialog of whichever row action is open: each one states its outcome before it runs. */
export function MemberActionDialogs({ workspace, action, onClose }: MemberActionDialogsProps) {
  const t = useTranslations("members");
  const remove = useRemoveMemberMutation();
  const transfer = useTransferOwnershipMutation();
  const member = action?.member ?? null;
  const name = member?.username ?? "";

  return (
    <>
      <EditMemberModal
        workspace={workspace}
        member={action?.kind === "edit" ? member : null}
        onClose={onClose}
      />
      <ResetPasswordModal
        workspaceId={workspace.id}
        member={action?.kind === "resetPassword" ? member : null}
        onClose={onClose}
      />

      <ActionDialog
        isOpen={action?.kind === "remove"}
        onClose={onClose}
        title={member?.managed ? t("remove.managedTitle", { name }) : t("remove.title", { name })}
        description={member?.managed ? t("remove.managedDescription") : t("remove.description")}
        confirmLabel={member?.managed ? t("remove.managedConfirm") : t("remove.confirm")}
        typeToConfirm={
          member?.managed
            ? { text: member.username, label: t("remove.managedType", { username: name }) }
            : undefined
        }
        onConfirm={async () => {
          if (!member) return;
          await remove.mutateAsync({ workspaceId: workspace.id, userId: member.userId });
          toast.success(
            member.managed ? t("remove.managedDone", { name }) : t("remove.done", { name }),
          );
        }}
      >
        {member?.managed && (
          <ul className="small t2 stack gap-1 list-disc pl-5">
            <li>{t("remove.managedEffectSignIn")}</li>
            <li>{t("remove.managedEffectData")}</li>
            <li className="font-medium">{t("remove.managedEffectUndo")}</li>
          </ul>
        )}
      </ActionDialog>

      <ActionDialog
        isOpen={action?.kind === "transfer"}
        onClose={onClose}
        title={t("transfer.title", { name })}
        description={t("transfer.description", { name })}
        confirmLabel={t("transfer.confirm")}
        onConfirm={async () => {
          if (!member) return;
          await transfer.mutateAsync({ workspaceId: workspace.id, userId: member.userId });
          toast.success(t("transfer.done", { name }));
        }}
      >
        {member?.managed && <p className="small t2">{t("transfer.effectManaged", { name })}</p>}
      </ActionDialog>

      <LeaveWorkspaceDialog
        workspace={workspace}
        isOpen={action?.kind === "leave"}
        onClose={onClose}
      />
    </>
  );
}
