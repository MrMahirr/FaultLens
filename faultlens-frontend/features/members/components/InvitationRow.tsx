"use client";

import { useTranslations } from "next-intl";
import { RefreshCw, Trash2 } from "lucide-react";
import { Badge, type BadgeVariant } from "@/shared/components/ui/Badge";
import { Button } from "@/shared/components/ui/Button";
import { cn } from "@/shared/lib/utils";
import { useDateFormat } from "@/shared/hooks/useDateFormat";
import type { WorkspaceProject } from "@/features/workspaces/types/workspace.types";
import { ProjectAccessText } from "./ProjectAccessText";
import type { Invitation, InvitationStatus } from "../types/member.types";

/** Five columns' worth of room from `sm` up; stacked below it, like the members table. */
export const INVITATION_GRID =
  "grid items-center gap-x-3 gap-y-2 px-4 py-3 grid-cols-1 " +
  "sm:grid-cols-[minmax(0,2.4fr)_minmax(0,0.8fr)_minmax(0,1.2fr)_13rem]";

const STATUS_VARIANT: Record<InvitationStatus, BadgeVariant> = {
  PENDING: "success",
  EXPIRED: "warning",
  INVITER_REMOVED: "error",
};

interface InvitationRowProps {
  invitation: Invitation;
  /** The workspace's projects, to name the ones the invitation gives. */
  projects: WorkspaceProject[];
  /** Which invitation is being resent right now (its button shows the busy state). */
  resending: boolean;
  animationDelay?: number;
  onResend: (invitation: Invitation) => void;
  onRevoke: (invitation: Invitation) => void;
}

export function InvitationRow({
  invitation,
  projects,
  resending,
  animationDelay,
  onResend,
  onRevoke,
}: InvitationRowProps) {
  const t = useTranslations("members.invitations");
  const tRoles = useTranslations("workspaces.roles");
  const dates = useDateFormat();
  const needsResend = invitation.status !== "PENDING";

  return (
    <div
      role="row"
      className={cn(
        "tr h-auto min-h-[56px] border-b border-border-default last:border-b-0",
        INVITATION_GRID,
        animationDelay !== undefined && "in",
      )}
      style={animationDelay !== undefined ? { animationDelay: `${animationDelay}ms` } : undefined}
    >
      <div role="cell" className="min-w-0">
        <p className="small font-medium truncate">{invitation.email}</p>
        <p className="xs t3 truncate">
          {invitation.invitedBy
            ? t("invitedBy", { name: invitation.invitedBy })
            : t("invitedByGone")}
          {" · "}
          {t("sent", { date: dates.date(invitation.createdAt) })}
        </p>
        <p className="xs t3 break-words">
          {t("access")}:{" "}
          <ProjectAccessText
            role={invitation.role}
            projectRoles={invitation.projectRoles}
            projects={projects}
          />
        </p>
        <p className="xs t4 truncate">
          {t("expires", { date: dates.dateTime(invitation.expiresAt) })}
        </p>
      </div>

      <div role="cell">
        <Badge mono variant="outline">
          {tRoles(invitation.role)}
        </Badge>
      </div>

      <div role="cell" className="stack gap-1.5">
        <div>
          <Badge variant={STATUS_VARIANT[invitation.status]} dot>
            {t(`status.${invitation.status}`)}
          </Badge>
        </div>
        {invitation.status !== "PENDING" && (
          <p className="xs t3">{t(`hint.${invitation.status}`)}</p>
        )}
      </div>

      <div role="cell" className="row gap-1 sm:justify-end">
        <Button
          variant={needsResend ? "secondary" : "ghost"}
          size="sm"
          loading={resending}
          icon={<RefreshCw size={13} aria-hidden="true" />}
          aria-label={t("resendLabel", { email: invitation.email })}
          onClick={() => onResend(invitation)}
        >
          {t("resend")}
        </Button>
        <Button
          variant="ghost"
          size="sm"
          className="text-error"
          icon={<Trash2 size={13} aria-hidden="true" />}
          aria-label={t("revokeLabel", { email: invitation.email })}
          onClick={() => onRevoke(invitation)}
        >
          {t("revoke")}
        </Button>
      </div>
    </div>
  );
}
