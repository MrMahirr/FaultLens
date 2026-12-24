import type { ReactNode } from "react";
import { getHelpMessages } from "@/features/help/lib/helpMessages";
import { HelpMessagesProvider } from "@/features/help/providers/HelpMessagesProvider";
import { DashboardShell } from "@/shared/components/layout/DashboardShell";

export default async function DashboardLayout({ children }: { children: ReactNode }) {
  const help = await getHelpMessages();

  return (
    <HelpMessagesProvider help={help}>
      <DashboardShell>{children}</DashboardShell>
    </HelpMessagesProvider>
  );
}
