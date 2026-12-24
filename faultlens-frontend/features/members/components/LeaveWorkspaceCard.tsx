"use client";

import { useState } from "react";
import { useTranslations } from "next-intl";
import { Building2, LogOut } from "lucide-react";
import { Button } from "@/shared/components/ui/Button";
import type { Workspace } from "@/features/workspaces/types/workspace.types";
import { LeaveWorkspaceDialog } from "./LeaveWorkspaceDialog";

/**
 * Where a plain member (or an admin who does not open the members page) leaves the workspace. An
 * owner hands the workspace over first (the last owner cannot leave), so they do not see it. A
 * staff account the company manages cannot leave (the company ends it): it gets the reason instead
 * of a button the server would always refuse.
 */
export function LeaveWorkspaceCard({ workspace }: { workspace: Workspace }) {
  const t = useTranslations("members.leave");
  const [open, setOpen] = useState(false);

  if (workspace.role === "OWNER") return null;

  return (
    <section className="card" aria-labelledby="ws-leave-title">
      <div className="panel-h">
        <h2 id="ws-leave-title" className="h3 row">
          <span className="t3 inline-flex" aria-hidden="true">
            {workspace.managed ? <Building2 size={15} /> : <LogOut size={15} />}
          </span>
          {workspace.managed ? t("managedTitle") : t("cardTitle")}
        </h2>
      </div>
      <div className="p-4 stack gap-4">
        {workspace.managed ? (
          <p className="small t3">{t("managedDescription", { workspace: workspace.name })}</p>
        ) : (
          <>
            <p className="small t3">{t("cardDescription")}</p>
            <div>
              <Button variant="danger" onClick={() => setOpen(true)}>
                {t("button")}
              </Button>
            </div>
            <LeaveWorkspaceDialog
              workspace={workspace}
              isOpen={open}
              onClose={() => setOpen(false)}
            />
          </>
        )}
      </div>
    </section>
  );
}
