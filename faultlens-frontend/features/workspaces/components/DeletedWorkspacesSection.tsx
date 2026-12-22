"use client";

import { useState } from "react";
import Link from "next/link";
import { useTranslations } from "next-intl";
import toast from "react-hot-toast";
import {
  AlertTriangle,
  ArrowRight,
  Building2,
  CheckCircle2,
  Clock,
  RefreshCw,
  RotateCcw,
  User,
} from "lucide-react";
import { Button } from "@/shared/components/ui/Button";
import { EmptyState } from "@/shared/components/feedback/EmptyState";
import { ErrorState } from "@/shared/components/feedback/ErrorState";
import { useDateFormat } from "@/shared/hooks/useDateFormat";
import { useMotionAllowed } from "@/shared/hooks/useMotionAllowed";
import { getApiErrorStatus } from "@/shared/api/errors";
import { cn } from "@/shared/lib/utils";
import { useUserId } from "@/features/auth/hooks/useUserId";
import { useDeletedWorkspacesQuery, workspaceKeys } from "../api/useWorkspacesQuery";
import { useRestoreWorkspaceMutation } from "../api/useWorkspaceMutations";
import { useWorkspaceRestoreDays } from "../hooks/useWorkspaceRestoreDays";
import { useWorkspaceQueryClient } from "../providers/ProjectProvider";
import { workspaceErrorCode, workspaceErrorMessage } from "../lib/errors";
import type { DeletedWorkspace, Workspace } from "../types/workspace.types";

interface RestoreBannerError {
  workspace: DeletedWorkspace;
  message: string;
  retryable: boolean;
}

/**
 * Lists soft-deleted workspaces owned by the caller that are still within their 30-day restore
 * window (`GET /workspaces/deleted`), showing each workspace's purge date and a Restore action
 * (`POST /workspaces/{id}/restore`). Handles 404 (restore window passed) and 409 CONCURRENT_CHANGE.
 */
export function DeletedWorkspacesSection() {
  const t = useTranslations("workspaces.deleted");
  const tCommon = useTranslations("common");
  const dates = useDateFormat();
  const motionAllowed = useMotionAllowed();
  const userId = useUserId();
  const queryClient = useWorkspaceQueryClient();
  const restoreDays = useWorkspaceRestoreDays();
  const { data: deleted, isLoading, isError, refetch } = useDeletedWorkspacesQuery();
  const restore = useRestoreWorkspaceMutation();

  const [restoringId, setRestoringId] = useState<number | null>(null);
  const [restoreError, setRestoreError] = useState<RestoreBannerError | null>(null);
  const [restoredWorkspace, setRestoredWorkspace] = useState<Workspace | null>(null);

  const handleRestore = async (workspace: DeletedWorkspace) => {
    if (restoringId !== null) return;
    setRestoringId(workspace.id);
    setRestoreError(null);
    setRestoredWorkspace(null);

    try {
      const restored = await restore.mutateAsync(workspace.id);
      setRestoredWorkspace(restored);
      toast.success(t("restoredToast", { name: restored.name }));
    } catch (error) {
      const status = getApiErrorStatus(error);
      const code = workspaceErrorCode(error);
      if (status === 404 || code === "WORKSPACE_NOT_FOUND") {
        setRestoreError({
          workspace,
          message: t("errors.windowPassed", { name: workspace.name }),
          retryable: false,
        });
        // Drop the expired workspace from the list immediately.
        if (userId !== null) {
          void queryClient.invalidateQueries({ queryKey: workspaceKeys.deleted(userId) });
        }
      } else if (status === 409 && code === "CONCURRENT_CHANGE") {
        setRestoreError({
          workspace,
          message: t("errors.concurrentChange", { name: workspace.name }),
          retryable: true,
        });
      } else {
        setRestoreError({
          workspace,
          message: workspaceErrorMessage(error, {}, t("errors.failed")),
          retryable: true,
        });
      }
    } finally {
      setRestoringId(null);
    }
  };

  return (
    <div className="stack gap-4">
      <header>
        <h2 className="h2">{t("title")}</h2>
        <p className="small t3 mt-1">{t("subtitle")}</p>
      </header>

      {restoredWorkspace && (
        <div className="banner c-ok between gap-3" role="status" aria-live="polite">
          <div className="row gap-2 min-w-0">
            <CheckCircle2 size={15} className="shrink-0" aria-hidden="true" />
            <p className="small">{t("restoredBanner", { name: restoredWorkspace.name })}</p>
          </div>
          <Link
            href={`/w/${encodeURIComponent(restoredWorkspace.slug)}/settings`}
            className="btn btn-sm shrink-0"
          >
            {t("openRestored")}
            <ArrowRight size={13} aria-hidden="true" />
          </Link>
        </div>
      )}

      {restoreError && (
        <div className="banner c-crit between gap-3" role="alert">
          <div className="row gap-2 min-w-0">
            <AlertTriangle size={15} className="shrink-0" aria-hidden="true" />
            <p className="small">{restoreError.message}</p>
          </div>
          {restoreError.retryable && (
            <Button
              variant="secondary"
              size="sm"
              loading={restoringId === restoreError.workspace.id}
              icon={<RefreshCw size={13} aria-hidden="true" />}
              onClick={() => void handleRestore(restoreError.workspace)}
            >
              {tCommon("retry")}
            </Button>
          )}
        </div>
      )}

      <section className="card" aria-labelledby="deleted-workspaces-list-title">
        <div className="panel-h">
          <h3 id="deleted-workspaces-list-title" className="h3 row">
            <span className="t3 inline-flex" aria-hidden="true">
              <RotateCcw size={15} />
            </span>
            {t("listTitle")}
            {deleted && (
              <span className="badge mono ol" aria-label={t("count", { count: deleted.length })}>
                {deleted.length}
              </span>
            )}
          </h3>
        </div>

        {isLoading ? (
          <div role="status" aria-busy="true" className="p-4 stack gap-3">
            <span className="sr">{tCommon("loading")}</span>
            {[0, 1].map((row) => (
              <div key={row} className="skel h-12" aria-hidden="true" />
            ))}
          </div>
        ) : isError ? (
          <ErrorState
            title={t("loadErrorTitle")}
            description={t("loadErrorDescription")}
            onRetry={() => void refetch()}
          />
        ) : !deleted || deleted.length === 0 ? (
          <EmptyState
            icon={<RotateCcw size={18} />}
            title={t("emptyTitle")}
            description={t("emptyDescription", { days: restoreDays })}
          />
        ) : (
          <>
            <ul className="m-0 p-0 list-none divide-y divide-border-default">
              {deleted.map((workspace, index) => (
                <li
                  key={workspace.id}
                  className={cn("between px-4 py-3 gap-4", motionAllowed && "in")}
                  style={motionAllowed ? { animationDelay: `${index * 30}ms` } : undefined}
                >
                  <div className="flex items-start gap-3 min-w-0 flex-1">
                    <span
                      className="w-8 h-8 rounded-md well grid place-items-center t3 shrink-0 mt-0.5"
                      aria-hidden="true"
                    >
                      {workspace.type === "PERSONAL" ? <User size={15} /> : <Building2 size={15} />}
                    </span>
                    <div className="min-w-0 stack gap-1">
                      <div className="row gap-2">
                        <p className="small font-medium truncate">{workspace.name}</p>
                        <span className="mono xs t3 truncate">{workspace.slug}</span>
                      </div>
                      <div className="row gap-3 xs t3">
                        <span>{t("deletedOn", { date: dates.date(workspace.deletedAt) })}</span>
                        <span className="row gap-1 text-warning">
                          <Clock size={12} aria-hidden="true" />
                          <time
                            dateTime={workspace.purgeAfter}
                            title={dates.dateTime(workspace.purgeAfter)}
                          >
                            {t("purgeAfter", { date: dates.date(workspace.purgeAfter) })}
                          </time>
                        </span>
                      </div>
                    </div>
                  </div>

                  <Button
                    variant="secondary"
                    size="sm"
                    loading={restoringId === workspace.id}
                    disabled={restoringId !== null}
                    icon={<RotateCcw size={14} aria-hidden="true" />}
                    aria-label={t("restoreAria", { name: workspace.name })}
                    onClick={() => void handleRestore(workspace)}
                  >
                    {t("restore")}
                  </Button>
                </li>
              ))}
            </ul>
            <p className="xs t3 px-4 py-3 border-t border-border-default">{t("sourcesNote")}</p>
          </>
        )}
      </section>
    </div>
  );
}
