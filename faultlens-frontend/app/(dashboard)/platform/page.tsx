"use client";

import { Suspense } from "react";
import { useTranslations } from "next-intl";
import { Settings2, Users } from "lucide-react";
import { PlatformGate } from "@/features/platform/components/PlatformGate";
import { SystemSettings } from "@/features/platform/components/SystemSettings";
import { UserManagement } from "@/features/platform/components/UserManagement";
import { SettingsTabLayout } from "@/features/settings/components/SettingsTabLayout";

/** The installation itself: instance settings and every user account. Platform admins only. */
function PlatformContent() {
  const t = useTranslations("platform");
  return (
    <PlatformGate>
      <SettingsTabLayout
        title={t("title")}
        subtitle={t("subtitle")}
        sectionsLabel={t("sections")}
        basePath="/platform"
        tabs={[
          {
            id: "system",
            label: t("tabs.system"),
            icon: <Settings2 size={16} />,
            content: <SystemSettings />,
          },
          {
            id: "users",
            label: t("tabs.users"),
            icon: <Users size={16} />,
            content: <UserManagement />,
          },
        ]}
      />
    </PlatformGate>
  );
}

export default function PlatformPage() {
  return (
    <Suspense>
      <PlatformContent />
    </Suspense>
  );
}
