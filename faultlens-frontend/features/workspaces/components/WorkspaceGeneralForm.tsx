"use client";

import { useRouter } from "next/navigation";
import { useTranslations } from "next-intl";
import { Building2, User } from "lucide-react";
import { useUpdateWorkspaceMutation } from "../api/useWorkspaceMutations";
import { canManageWorkspace } from "../lib/roles";
import type { Workspace } from "../types/workspace.types";
import { NamedSlugForm } from "./NamedSlugForm";

/** Name and slug of the workspace. Owners and admins edit; members only read. */
export function WorkspaceGeneralForm({ workspace }: { workspace: Workspace }) {
  const t = useTranslations("workspaces.settings.general");
  const tRoles = useTranslations("workspaces.roles");
  const router = useRouter();
  const update = useUpdateWorkspaceMutation();

  return (
    <section className="card" aria-labelledby="ws-general-title">
      <div className="panel-h">
        <h2 id="ws-general-title" className="h3 row">
          <span className="t3 inline-flex" aria-hidden="true">
            {workspace.type === "PERSONAL" ? <User size={15} /> : <Building2 size={15} />}
          </span>
          {t("title")}
        </h2>
        <span className="badge mono ol">{tRoles(workspace.role)}</span>
      </div>

      <div className="p-4 stack gap-4">
        <p className="small t3">{t("description")}</p>
        <div className="max-w-md">
          <NamedSlugForm
            initial={{ name: workspace.name, slug: workspace.slug }}
            readOnly={!canManageWorkspace(workspace.role)}
            readOnlyNote={t("readOnly")}
            copy={{
              nameLabel: t("name"),
              slugLabel: t("slug"),
              slugHint: (slug) => t("slugHint", { path: `/w/${slug}` }),
              submit: t("save"),
              slugChangeWarning: t("slugChangeWarning"),
            }}
            onSubmit={async (values) => {
              const changed = {
                ...(values.name !== workspace.name && { name: values.name }),
                ...(values.slug !== workspace.slug && { slug: values.slug }),
              };
              const saved = await update.mutateAsync({ id: workspace.id, input: changed });
              // The address of this very page changed with the slug.
              if (saved.slug !== workspace.slug) {
                router.replace(`/w/${encodeURIComponent(saved.slug)}/settings`);
              }
            }}
          />
        </div>
      </div>
    </section>
  );
}
