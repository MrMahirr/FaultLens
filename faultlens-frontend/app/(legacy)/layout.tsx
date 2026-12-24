"use client";

import type { ReactNode } from "react";
import { AuthGuard } from "@/shared/components/layout/AppShell";

export default function LegacyRedirectLayout({ children }: { children: ReactNode }) {
  return <AuthGuard>{children}</AuthGuard>;
}
