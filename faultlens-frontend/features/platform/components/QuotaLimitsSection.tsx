"use client";

import { useTranslations } from "next-intl";
import { Gauge } from "lucide-react";
import { Input } from "@/shared/components/ui/Input";
import {
  QUOTA_FIELDS,
  QUOTA_KINDS,
  quotaFieldError,
  type QuotaDraft,
  type QuotaField,
  type QuotaKind,
} from "@/features/platform/lib/quotas";

interface QuotaLimitsSectionProps {
  draft: QuotaDraft;
  onChange: (kind: QuotaKind, field: QuotaField, value: string) => void;
  disabled?: boolean;
}

/**
 * Limits per workspace, personal and company side by side: four whole numbers each (P11 / 22).
 * The form around it owns the values, the dirty state and the one save button.
 */
export function QuotaLimitsSection({ draft, onChange, disabled }: QuotaLimitsSectionProps) {
  const t = useTranslations("settings.system.limits");

  return (
    <section className="card @md:col-span-2" aria-labelledby="sys-limits">
      <div className="panel-h">
        <h3 id="sys-limits" className="h3 row">
          <span className="t3 inline-flex" aria-hidden="true">
            <Gauge size={15} />
          </span>
          {t("title")}
        </h3>
      </div>
      <div className="p-4 stack gap-4">
        <p className="xs t3">{t("hint")}</p>
        <div className="grid grid-cols-1 @md:grid-cols-2 gap-6">
          {QUOTA_KINDS.map((kind) => (
            <fieldset
              key={kind}
              className="stack gap-3 m-0 p-0 border-0 min-w-0"
              disabled={disabled}
            >
              <legend className="small font-medium mb-1">{t(`kinds.${kind}`)}</legend>
              {QUOTA_FIELDS.map((field) => {
                const error = quotaFieldError(field, draft[kind][field]);
                return (
                  <Input
                    key={field}
                    id={`sys-limit-${kind}-${field}`}
                    label={t(`fields.${field}`)}
                    hint={field === "dailyLines" ? t("dailyLinesHint") : undefined}
                    type="text"
                    inputMode="numeric"
                    autoComplete="off"
                    value={draft[kind][field]}
                    error={error ? t(`errors.${error}`) : undefined}
                    onChange={(e) => onChange(kind, field, e.target.value)}
                  />
                );
              })}
            </fieldset>
          ))}
        </div>
      </div>
    </section>
  );
}
