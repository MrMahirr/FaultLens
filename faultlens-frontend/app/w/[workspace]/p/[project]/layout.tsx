import type { ReactNode } from "react";
import { getHelpMessages } from "@/features/help/lib/helpMessages";
import { HelpMessagesProvider } from "@/features/help/providers/HelpMessagesProvider";
import { ProjectShell } from "@/features/workspaces/components/ProjectShell";

export default async function ProjectLayout({
  params,
  children,
}: {
  params: Promise<{ workspace: string; project: string }>;
  children: ReactNode;
}) {
  const help = await getHelpMessages();

  return (
    <HelpMessagesProvider help={help}>
      <ProjectShell params={params}>{children}</ProjectShell>
    </HelpMessagesProvider>
  );
}
