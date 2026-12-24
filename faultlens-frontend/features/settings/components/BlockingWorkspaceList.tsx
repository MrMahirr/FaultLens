"use client";

import Link from "next/link";
import { useTranslations } from "next-intl";
import { ExternalLink } from "lucide-react";
import type { BlockingWorkspace } from "@/features/settings/lib/workspaceDetails";

interface BlockingWorkspaceListProps {
  workspaces: BlockingWorkspace[];
  /** Called when a link is followed (e.g. to close the surrounding dialog). */
  onNavigate?: () => void;
}

/** Workspaces the user must hand over before the account can be deleted, each with its settings. */
export function BlockingWorkspaceList({ workspaces, onNavigate }: BlockingWorkspaceListProps) {
  const t = useTranslations("settings.account.dangerZone.modal");

  return (
    <ul className="m-0 p-0 list-none stack gap-1.5">
      {workspaces.map((ws) => (
        <li key={ws.key} className="between gap-2 well px-2.5 py-1.5">
          <span className="xs font-medium truncate">
            {ws.name}
            {ws.slug && ws.slug !== ws.name && <span className="mono t3 ml-1.5">({ws.slug})</span>}
          </span>
          {ws.settingsHref && (
            <Link
              href={ws.settingsHref}
              className="link xs inline-flex items-center gap-1 shrink-0"
              onClick={onNavigate}
            >
              {t("workspaceSettingsLink")}
              <ExternalLink size={11} aria-hidden="true" />
            </Link>
          )}
        </li>
      ))}
    </ul>
  );
}
