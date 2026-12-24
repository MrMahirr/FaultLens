"use client";

import { useState } from "react";
import { useTranslations } from "next-intl";
import toast from "react-hot-toast";
import { MailPlus, Send } from "lucide-react";
import { Button } from "@/shared/components/ui/Button";
import { EmptyState } from "@/shared/components/feedback/EmptyState";
import { ErrorState } from "@/shared/components/feedback/ErrorState";
import { useMotionAllowed } from "@/shared/hooks/useMotionAllowed";
import type { Workspace } from "@/features/workspaces/types/workspace.types";
import {
  useInvitationsQuery,
  useResendInvitationMutation,
  useRevokeInvitationMutation,
} from "../api/useMembers";
import type { Invitation } from "../types/member.types";
import { ActionDialog } from "./ActionDialog";
import { InvitationRow, INVITATION_GRID } from "./InvitationRow";
import { InviteModal } from "./InviteModal";
import { MemberErrorBanner } from "./MemberErrorBanner";
import { cn } from "@/shared/lib/utils";

function InvitationsSkeleton() {
  const t = useTranslations("members.page");
  return (
    <div role="status" aria-busy="true">
      <span className="sr">{t("invitationsTitle")}</span>
      {[0, 1].map((row) => (
        <div
          key={row}
          aria-hidden="true"
          className="px-4 py-3 border-b border-border-default last:border-b-0 stack gap-1.5"
        >
          <div className="skel h-3.5 w-52 max-w-full" />
          <div className="skel h-3 w-72 max-w-full" />
        </div>
      ))}
    </div>
  );
}

/**
 * The invitations that are not accepted yet: sent, expired, or whose inviter left. The last two
 * are shown with a hint to send them again (a new link); revoking asks first.
 */
export function PendingInvitations({ workspace }: { workspace: Workspace }) {
  const t = useTranslations("members");
  const motionAllowed = useMotionAllowed();
  const { data: invitations, isLoading, isError, refetch } = useInvitationsQuery(workspace.id);
  const resend = useResendInvitationMutation();
  const revoke = useRevokeInvitationMutation();
  const [inviteOpen, setInviteOpen] = useState(false);
  const [revoking, setRevoking] = useState<Invitation | null>(null);
  const [resendingId, setResendingId] = useState<number | null>(null);
  const [failure, setFailure] = useState<{ error: unknown; retry: () => void } | null>(null);

  const sendAgain = async (invitation: Invitation) => {
    setFailure(null);
    setResendingId(invitation.id);
    try {
      await resend.mutateAsync({ workspaceId: workspace.id, invitationId: invitation.id });
      toast.success(t("invitations.resent", { email: invitation.email }));
    } catch (error) {
      setFailure({ error, retry: () => void sendAgain(invitation) });
    } finally {
      setResendingId(null);
    }
  };

  return (
    <section className="card" aria-labelledby="invitations-title">
      <div className="panel-h">
        <h2 id="invitations-title" className="h3 row">
          <span className="t3 inline-flex" aria-hidden="true">
            <Send size={15} />
          </span>
          {t("page.invitationsTitle")}
          {invitations && <span className="badge mono ol">{invitations.length}</span>}
        </h2>
        <Button
          size="sm"
          icon={<MailPlus size={14} aria-hidden="true" />}
          onClick={() => setInviteOpen(true)}
        >
          {workspace.type === "COMPANY" ? t("actions.invite") : t("actions.invitePersonal")}
        </Button>
      </div>

      {failure && (
        <div className="m-4 mb-0">
          <MemberErrorBanner error={failure.error} onRetry={failure.retry} />
        </div>
      )}

      {isLoading ? (
        <InvitationsSkeleton />
      ) : isError || !invitations ? (
        <ErrorState
          title={t("invitations.loadError")}
          description={t("invitations.loadErrorDescription")}
          onRetry={() => void refetch()}
        />
      ) : invitations.length === 0 ? (
        <EmptyState
          icon={<Send size={18} />}
          title={t("invitations.emptyTitle")}
          description={t("invitations.emptyDescription")}
          action={{ label: t("actions.invite"), onClick: () => setInviteOpen(true) }}
        />
      ) : (
        <div role="table" className="@container" aria-label={t("invitations.label")}>
          <div role="rowgroup" className="@max-xl:sr-only">
            <div role="row" className={cn("tr th", INVITATION_GRID, "min-h-[34px] py-0")}>
              <div role="columnheader">{t("invitations.columns.invitation")}</div>
              <div role="columnheader">{t("invitations.columns.role")}</div>
              <div role="columnheader">{t("invitations.columns.status")}</div>
              <div role="columnheader" className="sr">
                {t("invitations.columns.actions")}
              </div>
            </div>
          </div>
          <div role="rowgroup">
            {invitations.map((invitation, index) => (
              <InvitationRow
                key={invitation.id}
                invitation={invitation}
                projects={workspace.projects}
                resending={resendingId === invitation.id}
                animationDelay={motionAllowed ? index * 30 : undefined}
                onResend={(target) => void sendAgain(target)}
                onRevoke={setRevoking}
              />
            ))}
          </div>
        </div>
      )}

      <InviteModal workspace={workspace} isOpen={inviteOpen} onClose={() => setInviteOpen(false)} />
      <ActionDialog
        isOpen={revoking !== null}
        onClose={() => setRevoking(null)}
        title={t("invitations.revokeTitle", { email: revoking?.email ?? "" })}
        description={t("invitations.revokeDescription")}
        confirmLabel={t("invitations.revokeConfirm")}
        onConfirm={async () => {
          if (!revoking) return;
          await revoke.mutateAsync({ workspaceId: workspace.id, invitationId: revoking.id });
          toast.success(t("invitations.revoked"));
        }}
      />
    </section>
  );
}
