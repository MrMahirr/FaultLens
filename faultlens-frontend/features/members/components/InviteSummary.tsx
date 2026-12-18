"use client";

import { useTranslations } from "next-intl";
import { useDateFormat } from "@/shared/hooks/useDateFormat";
import type { InvitationPreview } from "../types/member.types";

/** What the link is for, in the plain list the person decides on: workspace, who invited, the role, the address. */
export function InviteSummary({ preview }: { preview: InvitationPreview }) {
  const t = useTranslations("members.invitePage.summary");
  const tType = useTranslations("members.invitePage.type");
  const tRoles = useTranslations("workspaces.roles");
  const dates = useDateFormat();

  return (
    <dl className="kv card p-4">
      <dt>{t("workspace")}</dt>
      <dd className="font-medium break-words">
        {preview.workspaceName}{" "}
        <span className="badge mono ol ml-1">{tType(preview.workspaceType)}</span>
      </dd>
      <dt>{t("inviter")}</dt>
      <dd className="break-words">{preview.inviterUsername}</dd>
      <dt>{t("role")}</dt>
      <dd>{tRoles(preview.role)}</dd>
      <dt>{t("email")}</dt>
      <dd className="mono break-all">{preview.emailMasked}</dd>
      <dt>{t("expires")}</dt>
      <dd>{dates.dateTime(preview.expiresAt)}</dd>
    </dl>
  );
}
