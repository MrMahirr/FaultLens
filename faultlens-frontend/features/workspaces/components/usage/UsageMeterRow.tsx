"use client";

import { useId } from "react";
import { useFormatter, useTranslations } from "next-intl";
import { AlertTriangle, CheckCircle2, CircleSlash } from "lucide-react";
import type { UsageMeter } from "../../types/workspace.types";
import { isOverLimit, usageLevel, usagePercent, type UsageLevel } from "../../lib/usage";

export type UsageMeterKind = "dailyLines" | "projects" | "members" | "sources";

interface UsageMeterRowProps {
  kind: UsageMeterKind;
  meter: UsageMeter;
  /** The whole workspace has no limits. */
  unlimited: boolean;
  /** Extra line under the bar (when the lines reset, what members count). */
  hint?: string;
  /** Additional note below the status row (e.g. how daily lines are counted). */
  note?: string;
}

const BAR_COLOR: Record<UsageLevel, string> = {
  calm: "var(--fg-2)",
  warning: "var(--warn)",
  full: "var(--crit)",
  unlimited: "var(--fg-2)",
  unknown: "var(--fg-2)",
};

/**
 * One counted limit: name, used / limit, a bar and a short sentence. Colour backs the words, it
 * never replaces them. Over the limit (a limit lowered below what exists) the bar stays full and
 * the numbers stay true. Unlimited has no bar; an unreadable counter says so instead of 0.
 */
export function UsageMeterRow({ kind, meter, unlimited, hint, note }: UsageMeterRowProps) {
  const t = useTranslations("workspaces.usage");
  const format = useFormatter();
  const labelId = useId();
  const level = usageLevel(meter, unlimited);
  const percent = usagePercent(meter);
  const over = isOverLimit(meter);
  const hasBar = level === "calm" || level === "warning" || level === "full";

  const used = meter.used === null ? "" : format.number(meter.used);
  const limit = meter.limit === null ? "" : format.number(meter.limit);

  const status = (() => {
    if (level === "unlimited") return t("status.unlimited");
    if (level === "unknown") return t("status.unknown");
    if (over) return t("status.over");
    if (level === "full") return t("status.full");
    if (level === "warning") return t("status.warning", { percent });
    return t("status.calm", { percent });
  })();

  const valueText = t("valueText", { used, limit, status });

  const Icon =
    level === "calm" ? CheckCircle2 : level === "unlimited" ? CircleSlash : AlertTriangle;
  const tone = level === "full" ? "text-error" : level === "warning" ? "text-warning" : "t3";

  return (
    <li className="stack gap-1.5" data-level={level}>
      <div className="between gap-3">
        <span id={labelId} className="small font-medium">
          {t(`meters.${kind}`)}
        </span>
        <span className="mono small t2" data-testid={`usage-${kind}-numbers`}>
          {level === "unlimited"
            ? t("numbersUnlimited", { used: used || "—" })
            : level === "unknown"
              ? t("numbersUnknown", { limit })
              : t("numbers", { used, limit })}
        </span>
      </div>

      {/* Reserved height: the bar slot exists in every state, so nothing moves when data arrives. */}
      <div className="h-1">
        {hasBar && (
          <div
            className="bar"
            role="meter"
            aria-labelledby={labelId}
            aria-valuemin={0}
            aria-valuemax={meter.limit ?? undefined}
            aria-valuenow={Math.min(meter.used ?? 0, meter.limit ?? 0)}
            aria-valuetext={valueText}
          >
            <i style={{ width: `${percent}%`, ["--c" as string]: BAR_COLOR[level] }} />
          </div>
        )}
      </div>

      <div className="between gap-3 xs">
        <span className={`row gap-1 ${tone}`}>
          <Icon size={12} aria-hidden="true" />
          {status}
        </span>
        {hint && <span className="t3 text-right">{hint}</span>}
      </div>
      {note && <p className="xs t3">{note}</p>}
    </li>
  );
}
