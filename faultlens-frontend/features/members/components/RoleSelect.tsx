"use client";

import { useId } from "react";
import { useTranslations } from "next-intl";
import type { AssignableRole } from "../types/member.types";

const ROLES: AssignableRole[] = ["MEMBER", "ADMIN"];

interface RoleSelectProps {
  value: AssignableRole;
  onChange: (role: AssignableRole) => void;
  disabled?: boolean;
}

/** Admin or member (an owner only comes from a transfer), with what each of them may do. */
export function RoleSelect({ value, onChange, disabled }: RoleSelectProps) {
  const t = useTranslations("members");
  const tRoles = useTranslations("workspaces.roles");
  const id = useId();
  const hintId = `${id}-hint`;

  return (
    <div className="field">
      <label htmlFor={id} className="label">
        {t("roleField")}
      </label>
      <select
        id={id}
        className="input"
        value={value}
        disabled={disabled}
        aria-describedby={hintId}
        onChange={(e) => onChange(e.target.value as AssignableRole)}
      >
        {ROLES.map((role) => (
          <option key={role} value={role}>
            {tRoles(role)}
          </option>
        ))}
      </select>
      <p id={hintId} className="help">
        {t(`roleHints.${value}`)}
      </p>
    </div>
  );
}
