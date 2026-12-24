"use client";

import { Suspense, useEffect } from "react";
import { useRouter, useSearchParams } from "next/navigation";
import { useTranslations } from "next-intl";
import { LegacyProjectRedirect } from "@/features/workspaces/components/LegacyProjectRedirect";
import { usePlatformAdmin } from "@/features/auth/hooks/usePlatformAdmin";
import { MOVED_API_KEYS_TAB, settingsDestination } from "@/features/settings/lib/settingsRedirect";

/**
 * `/settings` shows nothing any more: its sections moved to where they belong (personal →
 * /account, installation → /platform, API keys → their project). Old links keep working.
 */
function SettingsRedirect() {
  const t = useTranslations("workspaces");
  const router = useRouter();
  const tab = useSearchParams()?.get("tab") ?? null;
  const isPlatformAdmin = usePlatformAdmin();
  const movedToProject = tab === MOVED_API_KEYS_TAB;

  useEffect(() => {
    if (!movedToProject) router.replace(settingsDestination(tab, isPlatformAdmin));
  }, [movedToProject, tab, isPlatformAdmin, router]);

  // Only an ADMIN of a project may manage its keys: open the page in a project where that holds.
  if (movedToProject) return <LegacyProjectRedirect to="/api-keys" preferRole="ADMIN" />;

  return (
    <div className="min-h-[40vh] flex items-center justify-center" role="status">
      <span className="spinner w-6 h-6 text-text-muted" aria-hidden="true" />
      <span className="sr">{t("redirecting")}</span>
    </div>
  );
}

export default function SettingsPage() {
  return (
    <Suspense>
      <SettingsRedirect />
    </Suspense>
  );
}
