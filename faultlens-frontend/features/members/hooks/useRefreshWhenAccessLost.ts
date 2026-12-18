"use client";

import { useEffect, useRef } from "react";
import { workspaceKeys } from "@/features/workspaces/api/useWorkspacesQuery";
import { useWorkspaceQueryClient } from "@/features/workspaces/providers/ProjectProvider";
import { memberErrorCode } from "../lib/errors";

/** The refusals that mean "your role or the workspace changed", not "try again". */
const ACCESS_LOST = new Set(["ACCESS_DENIED", "WORKSPACE_NOT_FOUND"]);

/**
 * An admin demoted (or removed) while a members or invitations page is open gets this refusal from
 * the list it asks for, and would stay on a load error that a retry cannot fix. The workspace list
 * carries the role, so reloading it makes the page follow (ManagersOnly leaves, or the workspace is
 * gone).
 *
 * Once per failure, never in a loop: reloading the workspaces reloads these lists too, and a list
 * that never had data goes back to "pending" while it retries, so "is it failing" flips on and off
 * with every round. The ref therefore only lets go on a success.
 */
export function useRefreshWhenAccessLost(query: { isSuccess: boolean; error: unknown }) {
  const client = useWorkspaceQueryClient();
  const handled = useRef(false);
  const lost = ACCESS_LOST.has(memberErrorCode(query.error) ?? "");

  useEffect(() => {
    if (query.isSuccess) {
      handled.current = false;
      return;
    }
    if (!lost || handled.current) return;
    handled.current = true;
    void client.invalidateQueries({ queryKey: workspaceKeys.all });
  }, [query.isSuccess, lost, client]);
}
