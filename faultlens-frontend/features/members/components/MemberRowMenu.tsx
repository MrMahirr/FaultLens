"use client";

import { useTranslations } from "next-intl";
import {
  KeyRound,
  LogOut,
  MoreHorizontal,
  Crown,
  SlidersHorizontal,
  UserMinus,
} from "lucide-react";
import { Dropdown, type DropdownItem } from "@/shared/components/ui/Dropdown";
import { hasAnyAction, type MemberActions } from "../lib/memberRules";
import type { WorkspaceMember } from "../types/member.types";

export type MemberAction = "edit" | "resetPassword" | "transfer" | "remove" | "leave";

interface MemberRowMenuProps {
  member: WorkspaceMember;
  actions: MemberActions;
  onAction: (action: MemberAction, member: WorkspaceMember) => void;
}

/**
 * The actions of one member row, only those the caller may do (MemberActions). Leaving that is not
 * possible is shown disabled with the reason, so the person is not left wondering where it went.
 */
export function MemberRowMenu({ member, actions, onAction }: MemberRowMenuProps) {
  const t = useTranslations("members");

  if (!hasAnyAction(actions)) return null;

  const items: DropdownItem[] = [];
  if (actions.edit) {
    items.push({
      value: "edit",
      label: t("menu.edit"),
      icon: <SlidersHorizontal size={14} aria-hidden="true" />,
    });
  }
  if (actions.resetPassword) {
    items.push({
      value: "resetPassword",
      label: t("menu.resetPassword"),
      icon: <KeyRound size={14} aria-hidden="true" />,
    });
  }
  if (actions.transfer) {
    items.push({
      value: "transfer",
      label: t("menu.transfer"),
      icon: <Crown size={14} aria-hidden="true" />,
    });
  }
  if (actions.leave) {
    items.push({
      value: "leave",
      label: t("menu.leave"),
      icon: <LogOut size={14} aria-hidden="true" />,
    });
  }
  if (actions.leaveBlock) {
    items.push({
      value: "leaveBlocked",
      label: t("menu.leave"),
      hint: actions.leaveBlock === "LAST_OWNER" ? t("menu.leaveLastOwner") : t("menu.leaveManaged"),
      icon: <LogOut size={14} aria-hidden="true" />,
      disabled: true,
    });
  }
  if (actions.remove) {
    items.push({
      value: "remove",
      label: member.managed ? t("menu.removeManaged") : t("menu.remove"),
      icon: <UserMinus size={14} aria-hidden="true" />,
      danger: true,
    });
  }

  return (
    <Dropdown
      label={t("list.menuLabel")}
      items={items}
      onSelect={(value) => onAction(value as MemberAction, member)}
      trigger={
        <button
          type="button"
          className="btn btn-ghost btn-sm btn-icon"
          aria-label={t("list.menu", { name: member.username })}
        >
          <MoreHorizontal size={16} aria-hidden="true" />
        </button>
      }
    />
  );
}
