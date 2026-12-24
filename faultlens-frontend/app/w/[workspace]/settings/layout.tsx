import type { ReactNode } from "react";
import { getHelpMessages } from "@/features/help/lib/helpMessages";
import { HelpMessagesProvider } from "@/features/help/providers/HelpMessagesProvider";
import { WorkspaceSettingsShell } from "@/features/workspaces/components/WorkspaceSettingsShell";

/** Workspace settings: no project, so no ProjectProvider; the workspace comes from the address. */
export default async function WorkspaceSettingsLayout({
  params,
  children,
}: {
  params: Promise<{ workspace: string }>;
  children: ReactNode;
}) {
  const help = await getHelpMessages();

  return (
    <HelpMessagesProvider help={help}>
      <WorkspaceSettingsShell params={params}>{children}</WorkspaceSettingsShell>
    </HelpMessagesProvider>
  );
}
