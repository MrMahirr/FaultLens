"use client";

import type { ReactNode } from "react";
import { useTranslations } from "next-intl";
import { PageHeader } from "@/shared/components/layout/PageHeader";
import { useSettingsWorkspace } from "../providers/WorkspaceSettingsProvider";
import { WorkspaceSettingsNav, type SettingsSectionId } from "./WorkspaceSettingsNav";

/** Header and tabs shared by the sections of a workspace's settings. */
export function WorkspaceSettingsView({
  children,
  counts,
}: {
  children: ReactNode;
  counts?: Partial<Record<SettingsSectionId, number | undefined>>;
}) {
  const t = useTranslations("workspaces.settings");
  const workspace = useSettingsWorkspace();
  return (
    <>
      <PageHeader title={t("title")} description={t("subtitle", { workspace: workspace.name })} />
      <WorkspaceSettingsNav counts={counts} />
      <div className="swA">{children}</div>
    </>
  );
}
