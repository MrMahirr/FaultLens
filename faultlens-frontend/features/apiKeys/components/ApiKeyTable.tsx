"use client";

import { useMemo } from "react";
import { useTranslations } from "next-intl";
import { Trash2 } from "lucide-react";
import { Badge } from "@/shared/components/ui/Badge";
import { Button } from "@/shared/components/ui/Button";
import { useConfirm } from "@/shared/components/ui/ConfirmDialog";
import { DataTable, type DataTableColumnDef } from "@/shared/components/ui/Table";
import { UserAttribution } from "@/shared/components/ui/UserAttribution";
import { useDateFormat } from "@/shared/hooks/useDateFormat";
import { useRevokeApiKeyMutation } from "../api/useApiKeys";
import type { ApiKey } from "../types/apiKey.types";

interface ApiKeyTableProps {
  keys: ApiKey[];
  loading: boolean;
  /** Source id to name, for the "bound to source" label of logs:ingest keys. */
  sourceNames: ReadonlyMap<number, string>;
}

/** The project's keys with their scopes and status; revoking asks for confirmation first. */
export function ApiKeyTable({ keys, loading, sourceNames }: ApiKeyTableProps) {
  const t = useTranslations("apiKeys");
  const dates = useDateFormat();
  const revoke = useRevokeApiKeyMutation();
  const { confirm, dialog } = useConfirm();

  const columns = useMemo<DataTableColumnDef<ApiKey>[]>(
    () => [
      {
        accessorKey: "name",
        header: t("columns.name"),
        cell: ({ row }) => (
          <div className="min-w-[9rem]">
            <div className="font-medium">{row.original.name}</div>
            {(row.original.createdBy || row.original.createdByDeleted) && (
              <div className="xs t3">
                <UserAttribution
                  username={row.original.createdBy}
                  deleted={row.original.createdByDeleted}
                />
              </div>
            )}
          </div>
        ),
      },
      {
        accessorKey: "displayKey",
        header: t("columns.key"),
        cell: ({ row }) => <code className="mono t2">{row.original.displayKey}</code>,
      },
      {
        id: "scopes",
        header: t("columns.scopes"),
        cell: ({ row }) => (
          <div className="row gap-1">
            {row.original.sourceId && (
              <span className="xs t3 basis-full">
                {t("sourceLabel", {
                  name: sourceNames.get(row.original.sourceId) ?? `#${row.original.sourceId}`,
                })}
              </span>
            )}
            {row.original.scopes.map((scope) => (
              <Badge key={scope} variant="outline" mono>
                {scope}
              </Badge>
            ))}
          </div>
        ),
      },
      {
        accessorKey: "lastUsedAt",
        header: t("columns.lastUsed"),
        cell: ({ row }) =>
          row.original.lastUsedAt ? (
            <span className="xs" title={row.original.lastUsedIp ?? undefined}>
              {dates.relative(row.original.lastUsedAt)}
            </span>
          ) : (
            <span className="xs t3">{t("never")}</span>
          ),
      },
      {
        id: "status",
        header: t("columns.status"),
        cell: ({ row }) => {
          const key = row.original;
          if (key.revokedAt) return <Badge dot>{t("revoked")}</Badge>;
          if (!key.active)
            return (
              <Badge variant="warning" dot>
                {t("expired")}
              </Badge>
            );
          return (
            <div className="stack gap-0.5">
              <Badge variant="success" dot>
                {t("active")}
              </Badge>
              <span className="xs t3">
                {key.expiresAt ? t("expires", { date: dates.date(key.expiresAt) }) : t("noExpiry")}
              </span>
            </div>
          );
        },
      },
      {
        id: "actions",
        header: t("columns.actions"),
        cell: ({ row }) =>
          row.original.active ? (
            <Button
              variant="ghost"
              size="sm"
              className="text-error"
              icon={<Trash2 size={14} aria-hidden="true" />}
              aria-label={t("revoke")}
              title={t("revoke")}
              onClick={() =>
                confirm({
                  title: t("revokeTitle", { name: row.original.name }),
                  description: t("revokeDescription"),
                  confirmLabel: t("revokeConfirm"),
                  onConfirm: () => revoke.mutateAsync(row.original.id),
                })
              }
            />
          ) : null,
      },
    ],
    [t, dates, confirm, revoke, sourceNames],
  );

  return (
    <>
      <DataTable
        label={t("list")}
        data={keys}
        columns={columns}
        loading={loading}
        enableSorting={false}
      />
      {dialog}
    </>
  );
}
