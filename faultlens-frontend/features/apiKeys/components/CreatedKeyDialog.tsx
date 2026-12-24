"use client";

import { useTranslations } from "next-intl";
import toast from "react-hot-toast";
import { AlertTriangle, Copy } from "lucide-react";
import { Button } from "@/shared/components/ui/Button";
import { Modal } from "@/shared/components/ui/Modal";
import { Endpoints } from "@/shared/api/endpoints";
import type { CreatedApiKey } from "../types/apiKey.types";

/** The token is shown exactly once: the API never returns it again. */
export function CreatedKeyDialog({
  created,
  onClose,
}: {
  created: CreatedApiKey | null;
  onClose: () => void;
}) {
  const t = useTranslations("apiKeys.created");

  const copy = async () => {
    if (!created) return;
    try {
      await navigator.clipboard.writeText(created.token);
      toast.success(t("copied"));
    } catch {
      // Clipboard unavailable (insecure context): the key stays selectable in the dialog.
    }
  };

  const example = created
    ? `curl -X POST ${Endpoints.DEPLOYMENTS.CREATE} \\\n  -H "Authorization: Bearer $FAULTLENS_API_KEY" \\\n  -H "Content-Type: application/json" \\\n  -d '{"service_name":"my-service","version":"v1.0.0","environment":"PRODUCTION","deployed_at":"2026-01-01T00:00:00Z"}'`
    : "";

  return (
    <Modal
      isOpen={created !== null}
      onClose={onClose}
      title={t("title")}
      description={created?.key.name}
      closeOnBackdrop={false}
      footer={
        <Button variant="primary" onClick={onClose}>
          {t("done")}
        </Button>
      }
    >
      <div className="banner c-warn" role="alert">
        <AlertTriangle size={14} aria-hidden="true" />
        <p className="small">{t("warning")}</p>
      </div>

      <div className="flex items-stretch gap-2">
        <code className="code flex-1 whitespace-pre-wrap break-all" data-testid="api-key-token">
          {created?.token}
        </code>
        <Button variant="secondary" icon={<Copy size={14} aria-hidden="true" />} onClick={copy}>
          {t("copy")}
        </Button>
      </div>

      {created?.key.scopes.includes("deployments:write") && (
        <section className="field">
          <h3 className="eyebrow">{t("usage")}</h3>
          <pre className="code">{example}</pre>
        </section>
      )}
    </Modal>
  );
}
