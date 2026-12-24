"use client";

import { useState } from "react";
import Link from "next/link";
import { useTranslations } from "next-intl";
import { Info, MailPlus, UserPlus, Users } from "lucide-react";
import { Button } from "@/shared/components/ui/Button";
import { EmptyState } from "@/shared/components/feedback/EmptyState";
import { ErrorState } from "@/shared/components/feedback/ErrorState";
import { useUserId } from "@/features/auth/hooks/useUserId";
import { HelpButton } from "@/features/help/components/HelpButton";
import type { Workspace } from "@/features/workspaces/types/workspace.types";
import { useMembersQuery } from "../api/useMembers";
import { CreateStaffModal } from "./CreateStaffModal";
import { InviteModal } from "./InviteModal";
import { MemberActionDialogs, type PendingMemberAction } from "./MemberActionDialogs";
import { MembersTable } from "./MembersTable";
import type { MemberAction } from "./MemberRowMenu";
import type { WorkspaceMember } from "../types/member.types";

function MembersSkeleton() {
  const t = useTranslations("members.list");
  return (
    <div role="status" aria-busy="true" className="stack gap-0">
      <span className="sr">{t("loading")}</span>
      {[0, 1, 2].map((row) => (
        <div
          key={row}
          aria-hidden="true"
          className="flex items-center gap-3 px-4 py-3 border-b border-border-default last:border-b-0"
        >
          <div className="skel w-7 h-7 rounded-full" />
          <div className="stack gap-1.5 flex-1">
            <div className="skel h-3.5 w-40 max-w-full" />
            <div className="skel h-3 w-56 max-w-full" />
          </div>
          <div className="skel h-5 w-16 hidden sm:block" />
        </div>
      ))}
    </div>
  );
}

/**
 * The people of a workspace for its owners and admins: the table with each row's actions, and the
 * two ways in. A company workspace adds staff accounts (a temporary password, shown once) or invites
 * by e-mail; a personal one can only invite, and says how to get staff accounts.
 */
export function MembersPanel({ workspace }: { workspace: Workspace }) {
  const t = useTranslations("members");
  const userId = useUserId();
  const actorId = userId === null ? null : Number(userId);
  const { data: members, isLoading, isError, refetch } = useMembersQuery(workspace.id);
  const [staffOpen, setStaffOpen] = useState(false);
  const [inviteOpen, setInviteOpen] = useState(false);
  const [action, setAction] = useState<PendingMemberAction | null>(null);
  const isCompany = workspace.type === "COMPANY";

  const handleAction = (kind: MemberAction, member: WorkspaceMember) => setAction({ kind, member });

  return (
    <section className="card" aria-labelledby="members-title">
      <div className="panel-h">
        <div className="flex items-center gap-1.5 min-w-0">
          <h2 id="members-title" className="h3 row">
            <span className="t3 inline-flex" aria-hidden="true">
              <Users size={15} />
            </span>
            {t("page.title")}
            {members && (
              <span
                className="badge mono ol"
                aria-label={t("list.count", { count: members.length })}
              >
                {members.length}
              </span>
            )}
          </h2>
          <HelpButton topic="member-invite" />
        </div>
        <div className="row gap-2">
          {isCompany && (
            <Button
              variant="secondary"
              size="sm"
              icon={<UserPlus size={14} aria-hidden="true" />}
              onClick={() => setStaffOpen(true)}
            >
              {t("actions.addStaff")}
            </Button>
          )}
          <Button
            size="sm"
            icon={<MailPlus size={14} aria-hidden="true" />}
            onClick={() => setInviteOpen(true)}
          >
            {isCompany ? t("actions.invite") : t("actions.invitePersonal")}
          </Button>
        </div>
      </div>

      {!isCompany && (
        <p className="banner c-info xs m-4 mb-0" role="note">
          <Info size={14} aria-hidden="true" />
          <span>
            {workspace.role === "OWNER" ? t("personalNoteOwner") : t("personalNote")}{" "}
            {workspace.role === "OWNER" && (
              <Link href={`/w/${encodeURIComponent(workspace.slug)}/settings`} className="link">
                {t("convert.cardTitle")}
              </Link>
            )}
          </span>
        </p>
      )}

      {isLoading ? (
        <MembersSkeleton />
      ) : isError || !members ? (
        <ErrorState
          title={t("list.loadError")}
          description={t("list.loadErrorDescription")}
          onRetry={() => void refetch()}
        />
      ) : members.length === 0 ? (
        <EmptyState
          icon={<Users size={18} />}
          title={t("list.emptyTitle")}
          description={t("list.emptyDescription")}
          action={{ label: t("actions.invite"), onClick: () => setInviteOpen(true) }}
        />
      ) : (
        <MembersTable
          members={members}
          actorRole={workspace.role}
          actorId={actorId}
          projects={workspace.projects}
          onAction={handleAction}
        />
      )}

      {isCompany && (
        <CreateStaffModal
          workspace={workspace}
          isOpen={staffOpen}
          onClose={() => setStaffOpen(false)}
        />
      )}
      <InviteModal workspace={workspace} isOpen={inviteOpen} onClose={() => setInviteOpen(false)} />
      <MemberActionDialogs workspace={workspace} action={action} onClose={() => setAction(null)} />
    </section>
  );
}
