import { getHelpMessages } from "@/features/help/lib/helpMessages";
import { HelpMessagesProvider } from "@/features/help/providers/HelpMessagesProvider";
import { WorkspaceHomeShell } from "@/features/workspaces/components/WorkspaceHomeShell";

/** A workspace's own address: its project, or the way forward when there is none yet. */
export default async function WorkspaceHomePage({
  params,
}: {
  params: Promise<{ workspace: string }>;
}) {
  const help = await getHelpMessages();

  return (
    <HelpMessagesProvider help={help}>
      <WorkspaceHomeShell params={params} />
    </HelpMessagesProvider>
  );
}
