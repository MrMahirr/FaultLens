"use client";

import { useTranslations } from "next-intl";
import { AlertTriangle, Gauge, RefreshCw } from "lucide-react";
import { Button } from "@/shared/components/ui/Button";
import { useDateFormat } from "@/shared/hooks/useDateFormat";
import { useWorkspaceUsage } from "../../api/useWorkspaceUsage";
import { usageLevel } from "../../lib/usage";
import { canManageWorkspace } from "../../lib/roles";
import type { Workspace } from "../../types/workspace.types";
import { UsageMeterRow } from "./UsageMeterRow";

/** Four meters of rows with the height of the real ones, so the card does not jump on arrival. */
function UsageSkeleton({ label }: { label: string }) {
  return (
    <div className="stack gap-4" role="status" aria-busy="true">
      <span className="sr">{label}</span>
      {[0, 1, 2, 3].map((row) => (
        <div key={row} className="skel h-12" aria-hidden="true" />
      ))}
    </div>
  );
}

/**
 * What a workspace has used of its limits (P11 / 22), for owners and admins: the daily log lines,
 * projects, members (open invitations count) and sources. It refreshes about once a minute while
 * the page is visible, and after anything that changes the workspace.
 */
export function WorkspaceUsageCard({ workspace }: { workspace: Workspace }) {
  const t = useTranslations("workspaces.usage");
  const tCommon = useTranslations("common");
  const dates = useDateFormat();
  const allowed = canManageWorkspace(workspace.role);
  const { data, isPending, isError, refetch, isFetching } = useWorkspaceUsage(
    workspace.id,
    allowed,
  );

  if (!allowed) return null;

  const linesFull = data !== undefined && usageLevel(data.dailyLines, data.unlimited) === "full";

  return (
    <section className="card" aria-labelledby="ws-usage-title">
      <div className="panel-h">
        <h2 id="ws-usage-title" className="h3 row">
          <span className="t3 inline-flex" aria-hidden="true">
            <Gauge size={15} />
          </span>
          {t("title")}
        </h2>
      </div>
      <div className="p-4 stack gap-4">
        <p className="small t3">{t("subtitle")}</p>

        {isPending && !isError && <UsageSkeleton label={tCommon("loading")} />}

        {isError && !data && (
          <div className="banner c-crit" role="alert">
            <AlertTriangle size={14} aria-hidden="true" />
            <div className="stack gap-2 min-w-0">
              <p>{t("error")}</p>
              <div>
                <Button
                  variant="secondary"
                  size="sm"
                  icon={<RefreshCw size={13} aria-hidden="true" />}
                  loading={isFetching}
                  onClick={() => void refetch()}
                >
                  {t("retry")}
                </Button>
              </div>
            </div>
          </div>
        )}

        {data && (
          <>
            {linesFull && (
              <p className="banner c-warn small" role="status">
                <AlertTriangle size={14} aria-hidden="true" />
                <span>{t("linesFull")}</span>
              </p>
            )}
            <ul className="stack gap-4 m-0 p-0 list-none">
              <UsageMeterRow
                kind="dailyLines"
                meter={data.dailyLines}
                unlimited={data.unlimited}
                hint={
                  data.unlimited || data.dailyLines.limit === null
                    ? undefined
                    : t("resetsAt", { time: dates.dateTime(data.resetsAt) })
                }
                note={t("dailyLinesHint")}
              />
              <UsageMeterRow kind="projects" meter={data.projects} unlimited={data.unlimited} />
              <UsageMeterRow
                kind="members"
                meter={data.members}
                unlimited={data.unlimited}
                hint={t("membersHint")}
              />
              <UsageMeterRow kind="sources" meter={data.sources} unlimited={data.unlimited} />
            </ul>
          </>
        )}
      </div>
    </section>
  );
}
