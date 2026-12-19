"use client";

import { useActiveWorkspace } from "@/features/workspaces/hooks/useActiveWorkspace";
import type { HostSourcePermission } from "../lib/hostSources";

/** The current workspace as far as source rules care; null while it is unknown. */
export function useHostSourcePolicy(): HostSourcePermission | null {
  return useActiveWorkspace();
}
