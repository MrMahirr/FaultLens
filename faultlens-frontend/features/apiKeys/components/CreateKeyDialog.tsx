"use client";

import { useState } from "react";
import { useTranslations } from "next-intl";
import { Button } from "@/shared/components/ui/Button";
import { Input } from "@/shared/components/ui/Input";
import { Modal } from "@/shared/components/ui/Modal";
import { useValidationMessage } from "@/shared/hooks/useValidationMessage";
import { cn } from "@/shared/lib/utils";
import { LogSourceType } from "@/shared/types/common.types";
import { HelpButton } from "@/features/help/components/HelpButton";
import { useSourcesQuery } from "@/features/sources/api/useSourceQuery";
import { useCreateApiKeyMutation } from "../api/useApiKeys";
import { API_KEY_SCOPES, type ApiKeyScope, type CreatedApiKey } from "../types/apiKey.types";

const EXPIRY_OPTIONS = ["30", "90", "365", "never"] as const;
type Expiry = (typeof EXPIRY_OPTIONS)[number];

export function CreateKeyDialog({
  isOpen,
  onClose,
  onCreated,
}: {
  isOpen: boolean;
  onClose: () => void;
  onCreated: (created: CreatedApiKey) => void;
}) {
  const t = useTranslations("apiKeys");
  const tCommon = useTranslations("common");
  const v = useValidationMessage();
  const create = useCreateApiKeyMutation();
  const [name, setName] = useState("");
  const [scopes, setScopes] = useState<ApiKeyScope[]>(["deployments:write"]);
  const [expiry, setExpiry] = useState<Expiry>("365");
  const [sourceId, setSourceId] = useState("");
  const { data: sources } = useSourcesQuery();
  const httpSources = (sources ?? []).filter((s) => s.type === LogSourceType.HTTP);
  const needsSource = scopes.includes("logs:ingest");
  const [touched, setTouched] = useState(false);

  const reset = () => {
    setName("");
    setScopes(["deployments:write"]);
    setExpiry("365");
    setTouched(false);
    setSourceId("");
  };

  const close = () => {
    reset();
    onClose();
  };

  const submit = () => {
    setTouched(true);
    if (!name.trim() || scopes.length === 0 || (needsSource && !sourceId)) return;
    create.mutate(
      {
        name: name.trim(),
        scopes,
        expiresInDays: expiry === "never" ? undefined : Number(expiry),
        sourceId: needsSource ? Number(sourceId) : undefined,
      },
      {
        onSuccess: (created) => {
          reset();
          onCreated(created);
        },
      },
    );
  };

  return (
    <Modal
      isOpen={isOpen}
      onClose={close}
      title={t("form.title")}
      help={<HelpButton topic="api-key" />}
      footer={
        <>
          <Button variant="secondary" onClick={close}>
            {tCommon("cancel")}
          </Button>
          <Button
            type="submit"
            form="create-api-key-form"
            variant="primary"
            loading={create.isPending}
          >
            {t("form.submit")}
          </Button>
        </>
      }
    >
      <form
        id="create-api-key-form"
        className="stack gap-4"
        noValidate
        onSubmit={(e) => {
          e.preventDefault();
          submit();
        }}
      >
        <Input
          label={t("form.name")}
          placeholder={t("form.namePlaceholder")}
          value={name}
          onChange={(e) => setName(e.target.value)}
          maxLength={100}
          error={touched && !name.trim() ? v("required") : undefined}
          required
          autoFocus
        />

        <fieldset className="field">
          <legend className="label mb-1.5">{t("form.scopes")}</legend>
          <div className="stack gap-2">
            {API_KEY_SCOPES.map((scope) => (
              <label key={scope} className="flex items-start gap-2.5 small">
                <input
                  type="checkbox"
                  className="check mt-0.5"
                  checked={scopes.includes(scope)}
                  onChange={(e) =>
                    setScopes((current) =>
                      e.target.checked ? [...current, scope] : current.filter((s) => s !== scope),
                    )
                  }
                />
                <span>
                  <span className="mono">{scope}</span>
                  <span className="block xs t3">{t(`scopeHelp.${scope}`)}</span>
                </span>
              </label>
            ))}
          </div>
          {touched && scopes.length === 0 && (
            <p className="err" role="alert">
              {t("form.scopeRequired")}
            </p>
          )}
        </fieldset>

        {needsSource && (
          <div className="field">
            <label htmlFor="api-key-source" className="label">
              {t("form.source")}
            </label>
            {httpSources.length === 0 ? (
              <p className="banner c-warn small">{t("form.noHttpSources")}</p>
            ) : (
              <select
                id="api-key-source"
                className={cn("input", touched && !sourceId && "is-error")}
                value={sourceId}
                onChange={(e) => setSourceId(e.target.value)}
                aria-describedby="api-key-source-hint"
              >
                <option value="" disabled>
                  {t("form.chooseSource")}
                </option>
                {httpSources.map((source) => (
                  <option key={source.id} value={source.id}>
                    {source.name}
                  </option>
                ))}
              </select>
            )}
            <p id="api-key-source-hint" className="help">
              {t("form.sourceHint")}
            </p>
            {touched && !sourceId && (
              <p className="err" role="alert">
                {t("form.sourceRequired")}
              </p>
            )}
          </div>
        )}

        <div className="field">
          <label htmlFor="api-key-expiry" className="label">
            {t("form.expiry")}
          </label>
          <select
            id="api-key-expiry"
            className="input"
            value={expiry}
            onChange={(e) => setExpiry(e.target.value as Expiry)}
          >
            {EXPIRY_OPTIONS.map((option) => (
              <option key={option} value={option}>
                {t(`form.expiryOptions.${option}`)}
              </option>
            ))}
          </select>
        </div>
      </form>
    </Modal>
  );
}
