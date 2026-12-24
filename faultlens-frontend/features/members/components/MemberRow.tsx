"use client";

import { useTranslations } from "next-intl";
import { Badge } from "@/shared/components/ui/Badge";
import { cn } from "@/shared/lib/utils";
import { useDateFormat } from "@/shared/hooks/useDateFormat";
import type { WorkspaceProject, WorkspaceRole } from "@/features/workspaces/types/workspace.types";
import { memberActions } from "../lib/memberRules";
import type { WorkspaceMember } from "../types/member.types";
import { ProjectAccessText } from "./ProjectAccessText";
import { MemberRowMenu, type MemberAction } from "./MemberRowMenu";

interface MemberRowProps {
  member: WorkspaceMember;
  actorRole: WorkspaceRole;
  actorId: number | null;
  ownerCount: number;
  /** The workspace's projects, to name the ones a member holds. */
  projects: WorkspaceProject[];
  /** Delay of the entry animation, when motion is allowed. */
  animationDelay?: number;
  onAction: (action: MemberAction, member: WorkspaceMember) => void;
}

/** The grid of a row: stacked below `@xl`, five columns from `@xl` up (MembersTable shares it). */
export const MEMBER_GRID =
  "grid items-center gap-x-3 gap-y-2 px-4 py-3 grid-cols-[minmax(0,1fr)_auto] " +
  "@xl:grid-cols-[minmax(0,2.2fr)_minmax(0,0.9fr)_minmax(0,1.2fr)_minmax(0,1.6fr)_2.25rem]";

function initials(name: string): string {
  return name.slice(0, 2).toUpperCase();
}

/** A label that only shows where the columns are gone (below `@xl`), so a stacked cell is not anonymous. */
function MobileLabel({ children }: { children: string }) {
  return <span className="xs t3 @xl:hidden mr-2">{children}</span>;
}

export function MemberRow({
  member,
  actorRole,
  actorId,
  ownerCount,
  projects,
  animationDelay,
  onAction,
}: MemberRowProps) {
  const t = useTranslations("members.list");
  const tRoles = useTranslations("workspaces.roles");
  const dates = useDateFormat();
  const actions = memberActions(actorRole, actorId, member, ownerCount);
  const isSelf = actorId !== null && member.userId === actorId;

  const address =
    member.email ??
    (member.pendingEmail ? t("pendingEmail", { email: member.pendingEmail }) : t("noEmail"));

  return (
    <div
      role="row"
      className={cn(
        "tr h-auto min-h-[56px] border-b border-border-default last:border-b-0",
        MEMBER_GRID,
        animationDelay !== undefined && "in",
      )}
      style={animationDelay !== undefined ? { animationDelay: `${animationDelay}ms` } : undefined}
    >
      <div role="cell" className="min-w-0 flex items-center gap-3 col-start-1 row-start-1">
        <span className="avatar" aria-hidden="true">
          {initials(member.username)}
        </span>
        <div className="min-w-0">
          <p className="small font-medium truncate">
            {member.username}
            {isSelf && <span className="ml-2 xs t3">{t("you")}</span>}
          </p>
          <p className="xs t3 truncate">{address}</p>
          <p className="xs t4 truncate hidden @2xl:block">
            {t("joined", { date: dates.date(member.joinedAt) })}
          </p>
        </div>
      </div>

      <div
        role="cell"
        className="@max-xl:col-span-2 @xl:col-start-2 @xl:row-start-1 flex items-center"
      >
        <MobileLabel>{t("columns.role")}</MobileLabel>
        <Badge mono variant={member.role === "OWNER" ? "accent" : "outline"}>
          {tRoles(member.role)}
        </Badge>
      </div>

      <div
        role="cell"
        className="@max-xl:col-span-2 @xl:col-start-3 @xl:row-start-1 flex items-center min-w-0"
      >
        <MobileLabel>{t("columns.access")}</MobileLabel>
        <span className="small t2 min-w-0 break-words">
          <ProjectAccessText
            role={member.role}
            projectRoles={member.projectRoles}
            projects={projects}
          />
        </span>
      </div>

      <div
        role="cell"
        className="@max-xl:col-span-2 @xl:col-start-4 @xl:row-start-1 flex flex-wrap items-center gap-1.5"
      >
        <MobileLabel>{t("columns.status")}</MobileLabel>
        {member.mustChangePassword ? (
          <Badge variant="warning" dot>
            {t("mustChange")}
          </Badge>
        ) : (
          <Badge variant="success" dot>
            {t("active")}
          </Badge>
        )}
        {member.managed && <Badge variant="info">{t("managed")}</Badge>}
      </div>

      <div role="cell" className="col-start-2 row-start-1 @xl:col-start-5 flex justify-end">
        <MemberRowMenu member={member} actions={actions} onAction={onAction} />
      </div>
    </div>
  );
}
