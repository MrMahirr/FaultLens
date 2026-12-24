"use client";

import { useId, useState } from "react";
import { useTranslations } from "next-intl";
import { Info } from "lucide-react";
import toast from "react-hot-toast";
import { Button } from "@/shared/components/ui/Button";
import { Modal } from "@/shared/components/ui/Modal";
import { HelpButton } from "@/features/help/components/HelpButton";
import type { Workspace } from "@/features/workspaces/types/workspace.types";
import { useUpdateMemberMutation } from "../api/useMembers";
import { useProjectRoleSelection } from "../hooks/useProjectRoleSelection";
import { sameAccess } from "../lib/projectAccess";
import type {
  AssignableRole,
  ProjectRoleAssignment,
  UpdateMemberInput,
  WorkspaceMember,
} from "../types/member.types";
import { MemberErrorBanner } from "./MemberErrorBanner";
import { ProjectAccessEditor } from "./ProjectAccessEditor";
import { RoleSelect } from "./RoleSelect";

interface EditMemberModalProps {
  workspace: Workspace;
  /** The member to change; null keeps the dialog closed. */
  member: WorkspaceMember | null;
  onClose: () => void;
}

/** Only what changed goes to the API; nothing changed means nothing to send. */
export function buildMemberUpdate(
  member: WorkspaceMember,
  role: AssignableRole,
  projectRoles: ProjectRoleAssignment[],
): UpdateMemberInput {
  const update: UpdateMemberInput = {};
  if (role !== member.role) update.role = role;
  // An admin reaches every project: their project roles are not worth a change.
  if (
    role === "MEMBER" &&
    (role !== member.role || !sameAccess(projectRoles, member.projectRoles))
  ) {
    update.projectRoles = projectRoles;
  }
  return update;
}

function EditMemberDialog({
  workspace,
  member,
  onClose,
}: {
  workspace: Workspace;
  member: WorkspaceMember;
  onClose: () => void;
}) {
  const t = useTranslations("members.edit");
  const tCommon = useTranslations("common");
  const update = useUpdateMemberMutation();
  const formId = useId();
  // An owner is not editable here (a transfer changes owners), so the role is admin or member.
  const [role, setRole] = useState<AssignableRole>(member.role === "ADMIN" ? "ADMIN" : "MEMBER");
  const { projectRoles, setProjectRoles, keepLive, hiddenAccess } = useProjectRoleSelection(
    workspace.projects,
    member.projectRoles,
  );

  // The baseline loses the same vanished projects as the form, so an untouched form is not "changed".
  const change = buildMemberUpdate(
    { ...member, projectRoles: keepLive(member.projectRoles) },
    role,
    projectRoles,
  );
  const changed = change.role !== undefined || change.projectRoles !== undefined;

  const submit = () => {
    if (!changed) return;
    update.mutate(
      { workspaceId: workspace.id, userId: member.userId, input: change },
      {
        onSuccess: () => {
          toast.success(t("saved"));
          onClose();
        },
      },
    );
  };

  return (
    <Modal
      isOpen
      onClose={update.isPending ? () => {} : onClose}
      title={t("title", { name: member.username })}
      help={<HelpButton topic="member-roles" />}
      description={t("description")}
      size="lg"
      footer={
        <>
          <Button variant="secondary" onClick={onClose} disabled={update.isPending}>
            {tCommon("cancel")}
          </Button>
          <Button
            type="submit"
            form={formId}
            variant="primary"
            loading={update.isPending}
            disabled={!changed}
            title={changed ? undefined : t("noChange")}
          >
            {t("save")}
          </Button>
        </>
      }
    >
      <form
        id={formId}
        noValidate
        className="stack gap-4"
        onSubmit={(e) => {
          e.preventDefault();
          submit();
        }}
      >
        <RoleSelect value={role} onChange={setRole} />
        <ProjectAccessEditor
          projects={workspace.projects}
          value={projectRoles}
          onChange={setProjectRoles}
          role={role}
        />
        {hiddenAccess && role === "MEMBER" && (
          <p className="banner c-info xs" role="note">
            <Info size={14} aria-hidden="true" />
            <span>{t("hiddenAccess")}</span>
          </p>
        )}
        <MemberErrorBanner error={update.error} onRetry={submit} />
      </form>
    </Modal>
  );
}

/** Role and project access of one member, in one form: the access depends on the role. */
export function EditMemberModal({ workspace, member, onClose }: EditMemberModalProps) {
  if (!member) return null;
  return (
    <EditMemberDialog key={member.userId} workspace={workspace} member={member} onClose={onClose} />
  );
}
