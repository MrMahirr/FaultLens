import { destinationWithoutWorkspace } from "@/features/workspaces/lib/defaults";

/**
 * Where to go after leaving a workspace: a project of another workspace (the one last used if it
 * still counts), else another workspace's home (it explains a missing project access), else the
 * account page, which is always there.
 */
export const destinationAfterLeaving = destinationWithoutWorkspace;
