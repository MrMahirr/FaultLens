"use client";

import { useTranslations } from "next-intl";
import { useMotionAllowed } from "@/shared/hooks/useMotionAllowed";
import type { WorkspaceProject, WorkspaceRole } from "@/features/workspaces/types/workspace.types";
import { ownersOf } from "../lib/memberRules";
import type { WorkspaceMember } from "../types/member.types";
import { MemberRow, MEMBER_GRID } from "./MemberRow";
import type { MemberAction } from "./MemberRowMenu";
import { cn } from "@/shared/lib/utils";

interface MembersTableProps {
  members: WorkspaceMember[];
  /** The caller's role in the workspace: decides which actions each row offers. */
  actorRole: WorkspaceRole;
  /** The caller's account id, to recognise their own row. */
  actorId: number | null;
  projects: WorkspaceProject[];
  onAction: (action: MemberAction, member: WorkspaceMember) => void;
}

/**
 * The members as an ARIA table over a CSS grid: five columns from `@xl` (576 px), and stacked
 * cards below, so it never scrolls sideways even when help is docked. Owners first, then admins,
 * then members, by name.
 */
export function MembersTable({
  members,
  actorRole,
  actorId,
  projects,
  onAction,
}: MembersTableProps) {
  const t = useTranslations("members.list");
  const motionAllowed = useMotionAllowed();
  const ownerCount = ownersOf(members);

  return (
    <div
      role="table"
      className="@container"
      aria-label={t("label")}
      aria-rowcount={members.length + 1}
    >
      <div role="rowgroup" className="@max-xl:sr-only">
        <div role="row" className={cn("tr th", MEMBER_GRID, "min-h-[34px] py-0")}>
          <div role="columnheader" className="col-start-1">
            {t("columns.member")}
          </div>
          <div role="columnheader" className="@xl:col-start-2">
            {t("columns.role")}
          </div>
          <div role="columnheader" className="@xl:col-start-3">
            {t("columns.access")}
          </div>
          <div role="columnheader" className="@xl:col-start-4">
            {t("columns.status")}
          </div>
          <div role="columnheader" className="@xl:col-start-5 sr">
            {t("columns.actions")}
          </div>
        </div>
      </div>
      <div role="rowgroup">
        {sortMembers(members).map((member, index) => (
          <MemberRow
            key={member.userId}
            member={member}
            actorRole={actorRole}
            actorId={actorId}
            ownerCount={ownerCount}
            projects={projects}
            animationDelay={motionAllowed ? index * 30 : undefined}
            onAction={onAction}
          />
        ))}
      </div>
    </div>
  );
}

const ROLE_ORDER: Record<WorkspaceRole, number> = { OWNER: 0, ADMIN: 1, MEMBER: 2 };

function sortMembers(members: WorkspaceMember[]): WorkspaceMember[] {
  return [...members].sort(
    (a, b) => ROLE_ORDER[a.role] - ROLE_ORDER[b.role] || a.username.localeCompare(b.username),
  );
}
