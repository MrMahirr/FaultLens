"use client";

import { useAuthConfig } from "@/features/auth/api/useAuthConfig";
import { WORKSPACE_RESTORE_WINDOW_DAYS } from "../lib/defaults";

/**
 * Effective soft-deleted workspace restore grace period in days from the public backend config
 * (`GET /api/v1/auth/config`, backed by `faultlens.workspaces.purge-after-days`). Falls back to
 * `WORKSPACE_RESTORE_WINDOW_DAYS` (30) only while loading or if the config request fails.
 */
export function useWorkspaceRestoreDays(): number {
  const { data } = useAuthConfig();
  const configured = data?.workspaceRestoreDays;
  return typeof configured === "number" && Number.isFinite(configured) && configured >= 0
    ? configured
    : WORKSPACE_RESTORE_WINDOW_DAYS;
}
