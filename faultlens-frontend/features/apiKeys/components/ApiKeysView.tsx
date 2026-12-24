"use client";

import { useMemo, useState } from "react";
import { useTranslations } from "next-intl";
import { KeyRound, Plus } from "lucide-react";
import { useCan } from "@/features/auth/hooks/useCan";
import { HelpButton } from "@/features/help/components/HelpButton";
import { useSourcesQuery } from "@/features/sources/api/useSourceQuery";
import { PageHeader } from "@/shared/components/layout/PageHeader";
import { Button } from "@/shared/components/ui/Button";
import { ErrorState } from "@/shared/components/feedback/ErrorState";
import { useApiKeysQuery } from "../api/useApiKeys";
import type { CreatedApiKey } from "../types/apiKey.types";
import { ApiKeyTable } from "./ApiKeyTable";
import { CreateKeyDialog } from "./CreateKeyDialog";
import { CreatedKeyDialog } from "./CreatedKeyDialog";

/**
 * API key management of the active project (the keys belong to it). Only project admins manage
 * keys: the API rejects everyone else, so they get an explanation instead of a failing list.
 */
export function ApiKeysView() {
  const t = useTranslations("apiKeys");
  const canManage = useCan("manageApiKeys");
  const { data: keys, isLoading, error, refetch } = useApiKeysQuery({ enabled: canManage });
  // Names are only a label for logs:ingest keys: without them the list still works (#id).
  const { data: sources } = useSourcesQuery({ enabled: canManage });
  const sourceNames = useMemo(() => new Map((sources ?? []).map((s) => [s.id, s.name])), [sources]);
  const [showCreate, setShowCreate] = useState(false);
  const [created, setCreated] = useState<CreatedApiKey | null>(null);

  if (!canManage) {
    return (
      <>
        <PageHeader title={t("title")} />
        <ErrorState title={t("forbiddenTitle")} description={t("forbiddenDescription")} />
      </>
    );
  }

  return (
    <>
      <PageHeader
        title={t("title")}
        description={t("subtitle")}
        help={<HelpButton topic="api-key" />}
        action={
          <Button
            variant="primary"
            icon={<Plus size={16} aria-hidden="true" />}
            onClick={() => setShowCreate(true)}
          >
            {t("create")}
          </Button>
        }
      />

      {error ? (
        // A failed load must never look like "no keys yet".
        <ErrorState
          error={error as Error}
          title={t("loadErrorTitle")}
          description={t("loadErrorDescription")}
          onRetry={() => void refetch()}
        />
      ) : !isLoading && (keys ?? []).length === 0 ? (
        <div className="card empty">
          <KeyRound size={18} aria-hidden="true" />
          <p className="h3 text-text-primary">{t("empty")}</p>
          <p className="small">{t("emptyHint")}</p>
        </div>
      ) : (
        <ApiKeyTable keys={keys ?? []} loading={isLoading} sourceNames={sourceNames} />
      )}

      <CreateKeyDialog
        isOpen={showCreate}
        onClose={() => setShowCreate(false)}
        onCreated={(result) => {
          setShowCreate(false);
          setCreated(result);
        }}
      />
      <CreatedKeyDialog created={created} onClose={() => setCreated(null)} />
    </>
  );
}
