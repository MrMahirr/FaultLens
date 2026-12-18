import type { WorkspaceRole } from "@/features/workspaces/types/workspace.types";
import type { WorkspaceMember } from "../types/member.types";

/** Why leaving is not on offer, so the menu can say it instead of just hiding the entry. */
export type LeaveBlock = "LAST_OWNER" | "MANAGED";

export interface MemberActions {
  /** Change the role and the project access (one form: the access depends on the role). */
  edit: boolean;
  remove: boolean;
  /** Leave the workspace (the row of the caller). */
  leave: boolean;
  leaveBlock: LeaveBlock | null;
  resetPassword: boolean;
  transfer: boolean;
}

const NONE: MemberActions = {
  edit: false,
  remove: false,
  leave: false,
  leaveBlock: null,
  resetPassword: false,
  transfer: false,
};

/**
 * What the caller may do to one member (ADR 0005): an owner acts on everybody, an admin only on
 * plain members (OWNER_PROTECTED, ADMIN_PROTECTED), the last owner cannot leave (LAST_OWNER) and a
 * staff account belongs to its company (ACCOUNT_MANAGED), a password is reset only where the
 * workspace manages the account (NOT_MANAGED), and ownership is handed over by an owner only.
 *
 * This only decides what the screen offers; the API refuses the rest, and the screen still has a
 * clear text for every refusal.
 */
export function memberActions(
  actorRole: WorkspaceRole,
  actorId: number | null,
  member: WorkspaceMember,
  ownerCount: number,
): MemberActions {
  if (actorRole === "MEMBER") return NONE;

  if (actorId !== null && member.userId === actorId) {
    const leaveBlock: LeaveBlock | null = member.managed
      ? "MANAGED"
      : member.role === "OWNER" && ownerCount <= 1
        ? "LAST_OWNER"
        : null;
    return { ...NONE, leave: leaveBlock === null, leaveBlock };
  }

  const mayAct = actorRole === "OWNER" || (actorRole === "ADMIN" && member.role === "MEMBER");
  if (!mayAct) return NONE;

  return {
    edit: member.role !== "OWNER",
    remove: true,
    leave: false,
    leaveBlock: null,
    resetPassword: member.managed,
    transfer: actorRole === "OWNER" && member.role !== "OWNER",
  };
}

export function ownersOf(members: readonly WorkspaceMember[]): number {
  return members.filter((member) => member.role === "OWNER").length;
}

/** Whether the row has anything to offer: an empty menu is not rendered. */
export function hasAnyAction(actions: MemberActions): boolean {
  return (
    actions.edit ||
    actions.remove ||
    actions.leave ||
    actions.leaveBlock !== null ||
    actions.resetPassword ||
    actions.transfer
  );
}
