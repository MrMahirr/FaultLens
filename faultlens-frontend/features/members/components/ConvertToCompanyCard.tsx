"use client";

import { useState } from "react";
import { useTranslations } from "next-intl";
import toast from "react-hot-toast";
import { Building2 } from "lucide-react";
import { Button } from "@/shared/components/ui/Button";
import type { Workspace } from "@/features/workspaces/types/workspace.types";
import { useConvertToCompanyMutation } from "../api/useMembers";
import { ActionDialog } from "./ActionDialog";

/**
 * "Firma alanına çevir": the owner of a personal workspace turns it into a company workspace, so it
 * can have staff accounts. One way: the confirmation says it cannot be undone. Nobody else, and no
 * company workspace, sees it.
 */
export function ConvertToCompanyCard({ workspace }: { workspace: Workspace }) {
  const t = useTranslations("members.convert");
  const convert = useConvertToCompanyMutation();
  const [open, setOpen] = useState(false);

  if (workspace.type !== "PERSONAL" || workspace.role !== "OWNER") return null;

  return (
    <section className="card" aria-labelledby="ws-convert-title">
      <div className="panel-h">
        <h2 id="ws-convert-title" className="h3 row">
          <span className="t3 inline-flex" aria-hidden="true">
            <Building2 size={15} />
          </span>
          {t("cardTitle")}
        </h2>
      </div>
      <div className="p-4 stack gap-4">
        <p className="small t3">{t("cardDescription")}</p>
        <div>
          <Button variant="secondary" onClick={() => setOpen(true)}>
            {t("button")}
          </Button>
        </div>
      </div>

      <ActionDialog
        isOpen={open}
        onClose={() => setOpen(false)}
        title={t("title", { workspace: workspace.name })}
        description={t("description")}
        confirmLabel={t("confirm")}
        onConfirm={async () => {
          await convert.mutateAsync({ workspaceId: workspace.id });
          toast.success(t("done"));
        }}
      >
        <ul className="small t2 stack gap-1 list-disc pl-5">
          <li>{t("effectStaff")}</li>
          <li>{t("effectKept")}</li>
          <li className="font-medium">{t("effectUndo")}</li>
        </ul>
      </ActionDialog>
    </section>
  );
}
