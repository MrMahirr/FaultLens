"use client";

import type { ReactNode } from "react";
import Link from "next/link";
import { useTranslations } from "next-intl";
import { ShieldAlert } from "lucide-react";
import { useAuthHydrated } from "@/features/auth/hooks/useAuthHydrated";
import { useAuthStore } from "@/features/auth/store/auth.store";
import { usePlatformAdmin } from "@/features/auth/hooks/usePlatformAdmin";

/**
 * Shows its children to platform administrators only; everyone else gets a plain refusal. The API
 * enforces the same rule (403): this only spares them a screen full of failed requests.
 */
export function PlatformGate({ children }: { children: ReactNode }) {
  const t = useTranslations("platform.forbidden");
  const tCommon = useTranslations("common");
  const isPlatformAdmin = usePlatformAdmin();
  const hydrated = useAuthHydrated();
  const hasToken = useAuthStore((state) => state.token !== null);
  const hasUser = useAuthStore((state) => state.user !== null);

  // The role is known from the token; after a reload it arrives with the restored session. Until
  // then nobody is refused: that would flash "forbidden" at administrators.
  if (!hydrated || (!hasToken && hasUser)) {
    return (
      <div className="min-h-[50vh] grid place-items-center p-6" role="status">
        <span className="sr">{tCommon("loading")}</span>
        <div className="skel h-24 w-full max-w-md" aria-hidden="true" />
      </div>
    );
  }

  if (!isPlatformAdmin) {
    return (
      <div className="min-h-[50vh] grid place-items-center p-6">
        <div className="card empty max-w-md w-full">
          <ShieldAlert size={20} className="t3" aria-hidden="true" />
          <p className="mono xs t3">403</p>
          <h1 className="h2 text-text-primary">{t("title")}</h1>
          <p className="small t2">{t("description")}</p>
          <Link href="/account" className="btn btn-sm mt-3">
            {t("action")}
          </Link>
        </div>
      </div>
    );
  }
  return <>{children}</>;
}
