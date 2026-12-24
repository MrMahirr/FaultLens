"use client";

import type { ReactNode } from "react";
import { AppShell, AuthGuard } from "@/shared/components/layout/AppShell";

/** Authenticated shell for top-level non-project pages (`/account`, `/platform`, `/settings`). */
export function DashboardShell({ children }: { children: ReactNode }) {
  return (
    <AuthGuard>
      <AppShell>{children}</AppShell>
    </AuthGuard>
  );
}
