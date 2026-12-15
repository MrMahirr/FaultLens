"use client";

import type { ReactNode } from "react";
import { useTranslations } from "next-intl";
import { PageHeader } from "@/shared/components/layout/PageHeader";
import { useSettingsWorkspace } from "../providers/WorkspaceSettingsProvider";
import { WorkspaceSettingsNav } from "./WorkspaceSettingsNav";

/** Header and tabs shared by the sections of a workspace's settings. */
export function WorkspaceSettingsView({ children }: { children: ReactNode }) {
  const t = useTranslations("workspaces.settings");
  const workspace = useSettingsWorkspace();
  return (
    <>
      <PageHeader title={t("title")} description={t("subtitle", { workspace: workspace.name })} />
      <WorkspaceSettingsNav />
      <div className="swA">{children}</div>
    </>
  );
}
