"use client";

import { useState } from "react";
import { useTranslations } from "next-intl";
import toast from "react-hot-toast";
import { MoreVertical, Wifi, WifiOff, TestTube, Trash2, Send, Pencil } from "lucide-react";
import { Modal } from "@/shared/components/ui/Modal";
import { LogSourceType } from "@/shared/types/common.types";
import { Badge } from "@/shared/components/ui/Badge";
import { Button } from "@/shared/components/ui/Button";
import { Dropdown, type DropdownItem } from "@/shared/components/ui/Dropdown";
import { useConfirm } from "@/shared/components/ui/ConfirmDialog";
import { useDateFormat } from "@/shared/hooks/useDateFormat";
import type { LogSourceDto } from "@/features/sources/types/source.types";
import {
  useDeleteSourceMutation,
  useTestConnectionMutation,
  useToggleSourceMutation,
} from "@/features/sources/api/useSourceMutation";
import { useCan } from "@/features/auth/hooks/useCan";
import { SourceDetailModal } from "./SourceDetailModal";
import { SourceStatus } from "./SourceStatus";
import { IngestSetup } from "./IngestSetup";
import { AddSourceModal } from "./AddSourceModal";
import { SourceBlockedNotice } from "./SourceBlockedNotice";
import { SourceQuotaNotice } from "./SourceQuotaNotice";
import { useHostSourcePolicy } from "../hooks/useHostSourcePolicy";
import { isHostSourceBlocked, isQuotaPaused, sourceErrorCodeIn } from "../lib/hostSources";

/* ── Props ─────────────────────────────────────────────────── */

interface SourceCardProps {
  source: LogSourceDto;
  /** Position in the grid (staggered entry animation). */
  index: number;
}

function parseConfig(raw?: string): Record<string, string> {
  try {
    return raw ? JSON.parse(raw) : {};
  } catch {
    return {};
  }
}

/* ── Component ─────────────────────────────────────────────── */

function SourceCard({ source, index }: SourceCardProps) {
  const t = useTranslations("sources");
  const tToast = useTranslations("sources.toast");
  const tErrors = useTranslations("sources.errors");
  const dates = useDateFormat();
  const [isModalOpen, setIsModalOpen] = useState(false);
  const [isEditOpen, setIsEditOpen] = useState(false);
  const [showIngest, setShowIngest] = useState(false);
  const testConnection = useTestConnectionMutation();
  const toggleSource = useToggleSourceMutation();
  const deleteSource = useDeleteSourceMutation();
  const canEdit = useCan("edit");
  const canDelete = useCan("delete");
  const { confirm, dialog } = useConfirm();
  const config = parseConfig(source.config);
  const blocked = isHostSourceBlocked(source, useHostSourcePolicy());
  const refusedCode = sourceErrorCodeIn(source.lastError);
  // The daily quota stopped it: it resumes after 00:00 UTC, so a connection test cannot help.
  const quotaPaused = !blocked && isQuotaPaused(source);

  // The API enforces the same rules (EDITOR: toggle/edit/test, ADMIN: delete); hiding avoids 403s.
  const menuItems: DropdownItem[] = [];
  // A blocked source can only be disabled or deleted: editing, enabling and testing would fail.
  if (canEdit && !blocked) {
    menuItems.push({
      label: t("edit"),
      value: "edit",
      icon: <Pencil size={14} />,
    });
  }
  if (canEdit && (!blocked || source.enabled)) {
    menuItems.push({
      label: source.enabled ? t("disable") : t("enable"),
      value: "toggle",
      icon: source.enabled ? <WifiOff size={14} /> : <Wifi size={14} />,
    });
  }
  if (canDelete) {
    menuItems.push({
      label: t("delete"),
      value: "delete",
      danger: true,
      icon: <Trash2 size={14} />,
    });
  }

  const handleMenu = (value: string) => {
    if (value === "edit") {
      setIsEditOpen(true);
    } else if (value === "toggle") {
      toggleSource.mutate({ id: source.id, enabled: !source.enabled });
    } else if (value === "delete") {
      confirm({
        title: t("deleteTitle", { name: source.name }),
        description: t("deleteDescription"),
        confirmLabel: t("deleteConfirm"),
        onConfirm: () => deleteSource.mutateAsync(source.id),
      });
    }
  };

  const failing =
    !blocked && !quotaPaused && source.enabled && source.health === "ERROR" && source.lastError;
  // The collector's own text for a refused source is a code; show ours instead.
  const errorText = refusedCode ? tErrors(refusedCode) : source.lastError;

  return (
    <li className={`list-none in d${Math.min(index + 1, 8)}`}>
      <article
        className="card p-4 h-full flex flex-col gap-3"
        style={failing ? { boxShadow: "inset 2px 0 0 var(--crit)" } : undefined}
        aria-labelledby={`source-${source.id}`}
      >
        <div className="between">
          <SourceStatus status={source.status} />
          {menuItems.length > 0 && (
            <Dropdown
              label={t("actions")}
              trigger={
                <button
                  type="button"
                  className="btn btn-ghost btn-sm btn-icon"
                  aria-label={t("actions")}
                >
                  <MoreVertical size={16} aria-hidden="true" />
                </button>
              }
              items={menuItems}
              onSelect={handleMenu}
            />
          )}
        </div>

        <div>
          {/* The name opens the detail dialog; the card itself is not a button (nested controls). */}
          <h3 id={`source-${source.id}`} className="h3 text-[15px]">
            <button
              type="button"
              className="text-left hover:underline underline-offset-4"
              onClick={() => setIsModalOpen(true)}
            >
              {source.name}
            </button>
          </h3>
          <div className="row mt-1.5">
            <Badge variant="outline">{t(`types.${source.type}`)}</Badge>
            {!source.enabled && <Badge>{t("disabledBadge")}</Badge>}
          </div>
        </div>

        <dl className="stack gap-1 xs t3 m-0">
          {config.namespace && (
            <div>
              <dt className="inline">{t("namespace")}: </dt>
              <dd className="inline mono t2 m-0">{config.namespace}</dd>
            </div>
          )}
          {config.host && (
            <div>
              <dt className="inline">{t("host")}: </dt>
              <dd className="inline mono t2 m-0">{config.host}</dd>
            </div>
          )}
          <div>{t("lastLog", { time: dates.relative(source.lastSeenAt) })}</div>
          {blocked && <SourceBlockedNotice className="break-words" />}
          {quotaPaused && <SourceQuotaNotice className="break-words" />}
          {failing && (
            <p
              className="text-error break-words"
              title={source.lastErrorAt ? dates.dateTimeLong(source.lastErrorAt) : undefined}
              data-testid="source-last-error"
              role="status"
            >
              {source.lastErrorAt
                ? t("lastError", {
                    time: dates.relative(source.lastErrorAt),
                    error: errorText!,
                  })
                : t("lastErrorNoTime", { error: errorText! })}
            </p>
          )}
          {source.enabled && source.collectorInstance && (
            <p className="ellipsis" title={source.collectorInstance}>
              {t.rich("collector", {
                instance: source.collectorInstance,
                m: (chunks) => <span className="mono">{chunks}</span>,
              })}
            </p>
          )}
        </dl>

        {source.type === LogSourceType.HTTP ? (
          <div className="mt-auto pt-1">
            <Button
              variant="secondary"
              size="sm"
              fullWidth
              icon={<Send size={14} aria-hidden="true" />}
              onClick={() => setShowIngest(true)}
            >
              {t("ingestUrl")}
            </Button>
          </div>
        ) : (
          canEdit &&
          !blocked &&
          !quotaPaused && (
            <div className="mt-auto pt-1">
              <Button
                variant="secondary"
                size="sm"
                fullWidth
                icon={<TestTube size={14} aria-hidden="true" />}
                loading={testConnection.isPending}
                onClick={() =>
                  testConnection.mutate(
                    { id: source.id },
                    {
                      onSuccess: (res) => {
                        if (res.connected) {
                          toast.success(tToast("testOk"));
                        } else if (res.errorCode === "HOST_KEY_UNVERIFIED") {
                          toast.error(tToast("hostKeyUnverified"));
                        } else if (res.errorCode === "HOST_KEY_MISMATCH") {
                          toast.error(tToast("hostKeyMismatch"));
                        } else {
                          toast.error(res.errorMessage || tToast("connectFailed"));
                        }
                      },
                      onError: (error) => toast.error(error.message || tToast("connectFailed")),
                    },
                  )
                }
                title={t("testHint")}
              >
                {t("test")}
              </Button>
            </div>
          )
        )}
      </article>

      <SourceDetailModal
        isOpen={isModalOpen}
        onClose={() => setIsModalOpen(false)}
        source={source}
      />
      {canEdit && !blocked && (
        <AddSourceModal
          isOpen={isEditOpen}
          onClose={() => setIsEditOpen(false)}
          editingSource={source}
        />
      )}
      {source.type === LogSourceType.HTTP && (
        <Modal
          isOpen={showIngest}
          onClose={() => setShowIngest(false)}
          title={source.name}
          size="lg"
        >
          <IngestSetup sourceId={source.id} sourceName={source.name} />
        </Modal>
      )}
      {dialog}
    </li>
  );
}

export { SourceCard };
