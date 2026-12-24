"use client";

import { useState } from "react";
import { useTranslations } from "next-intl";
import { AlertTriangle, Trash2 } from "lucide-react";
import { Button } from "@/shared/components/ui/Button";
import { useWorkspaceRestoreDays } from "../hooks/useWorkspaceRestoreDays";
import { canDeleteWorkspace } from "../lib/defaults";
import type { Workspace } from "../types/workspace.types";
import { DeleteWorkspaceDialog } from "./DeleteWorkspaceDialog";

/**
 * Danger zone card in workspace general settings (P11 / 23).
 * Visible only to the workspace OWNER of a non-default COMPANY workspace (mirrors the backend
 * rules refusing non-owners, personal workspaces, and the default workspace id 1).
 */
export function WorkspaceDangerZoneCard({ workspace }: { workspace: Workspace }) {
  const t = useTranslations("workspaces.dangerZone");
  const restoreDays = useWorkspaceRestoreDays();
  const [openedAt, setOpenedAt] = useState<number | null>(null);

  if (!canDeleteWorkspace(workspace)) return null;

  return (
    <section
      className="card border-[color-mix(in_srgb,var(--crit)_38%,transparent)]"
      aria-labelledby="ws-danger-title"
    >
      <div className="panel-h border-b-[color-mix(in_srgb,var(--crit)_25%,transparent)]">
        <h2 id="ws-danger-title" className="h3 row text-error">
          <AlertTriangle size={15} aria-hidden="true" />
          {t("title")}
        </h2>
        <span className="xs t3">{t("subtitle")}</span>
      </div>

      <div className="p-4 between gap-4">
        <div className="stack gap-1 min-w-0 max-w-xl">
          <p className="small font-medium">{t("deleteTitle")}</p>
          <p className="xs t3">{t("deleteDescription", { days: restoreDays })}</p>
        </div>

        <Button
          type="button"
          variant="danger"
          size="sm"
          icon={<Trash2 size={14} aria-hidden="true" />}
          onClick={() => setOpenedAt(Date.now())}
        >
          {t("deleteButton")}
        </Button>
      </div>

      <DeleteWorkspaceDialog
        workspace={workspace}
        isOpen={openedAt !== null}
        openedAt={openedAt}
        onClose={() => setOpenedAt(null)}
      />
    </section>
  );
}
