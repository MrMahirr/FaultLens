import { type ReactNode } from "react";
import { cn } from "@/shared/lib/utils";

/* ── Types ─────────────────────────────────────────────────── */

interface PageHeaderProps {
  title: string;
  description?: string;
  action?: ReactNode;
  /** Contextual help trigger, rendered beside the heading. */
  help?: ReactNode;
  className?: string;
}

/* ── Component (Instrument .page-head) ─────────────────────── */

function PageHeader({ title, description, action, help, className }: PageHeaderProps) {
  return (
    <div className={cn("page-head mb-5", className)}>
      <div className="min-w-0">
        <div className="flex items-center gap-2">
          <h1 className="h1 min-w-0 break-words">{title}</h1>
          {help}
        </div>
        {description && <p className="mt-1.5 small t3">{description}</p>}
      </div>

      {action && <div className="shrink-0 flex flex-wrap items-center gap-2">{action}</div>}
    </div>
  );
}

export { PageHeader, type PageHeaderProps };
