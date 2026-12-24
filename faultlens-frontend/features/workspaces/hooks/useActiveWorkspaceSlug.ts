"use client";

import { usePathname } from "next/navigation";
import { useOptionalProject } from "../providers/ProjectProvider";
import { getLastUsedProject } from "./lastProject";
import { workspaceSlugFromPath } from "./projectPath";

/**
 * Slug of the workspace the user is working in, without fetching anything: the open project's,
 * else the one in the address (`/w/{workspace}/settings`), else the tab's last project's (account
 * and platform screens). Null when none is known yet.
 */
export function useActiveWorkspaceSlug(): string | null {
  const active = useOptionalProject();
  const pathname = usePathname() ?? "";
  if (active) return active.workspace.slug;
  return workspaceSlugFromPath(pathname) ?? getLastUsedProject()?.workspaceSlug ?? null;
}
