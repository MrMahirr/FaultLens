"use client";

import type { ReactNode } from "react";
import { useTranslations } from "next-intl";
import { cn } from "@/shared/lib/utils";

export interface UserAttributionProps {
  /** Username returned by the API (null when anonymized/deleted or for system actions). */
  username: string | null | undefined;
  /** True when the underlying user account has been deleted (`*_deleted` flag from backend). */
  deleted?: boolean;
  /** Shown when neither a username nor `deleted` is set (e.g. "System" or "Unassigned"). */
  fallback?: ReactNode;
  /** Class applied to an active username. */
  className?: string;
  /** Additional classes applied to the muted deleted-user label. */
  deletedClassName?: string;
}

/**
 * Shared attribution label for authors, assignees, actors, resolvers, and creators.
 * Renders a muted, italicized "Silinmiş kullanıcı" / "Deleted user" label whenever `deleted` is
 * true, keeping AA contrast via `--fg-3` (`t3`).
 */
export function UserAttribution({
  username,
  deleted = false,
  fallback = null,
  className,
  deletedClassName,
}: UserAttributionProps) {
  const t = useTranslations("common");

  if (deleted) {
    return (
      <span className={cn("italic t3", deletedClassName)} data-deleted-user="true">
        {t("deletedUser")}
      </span>
    );
  }

  if (username) {
    return <span className={className}>{username}</span>;
  }

  return <>{fallback}</>;
}
