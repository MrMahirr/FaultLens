"use client";

import { Suspense } from "react";
import { useTranslations } from "next-intl";
import { Palette, User, Bell } from "lucide-react";
import { AppearanceSettings } from "@/features/settings/components/AppearanceSettings";
import { AccountSettings } from "@/features/settings/components/AccountSettings";
import { NotificationSettings } from "@/features/settings/components/NotificationSettings";
import { SettingsTabLayout } from "@/features/settings/components/SettingsTabLayout";

/** Personal settings: how the app looks for you, who you are, how you are notified. */
function AccountContent() {
  const t = useTranslations("account");
  return (
    <SettingsTabLayout
      title={t("title")}
      subtitle={t("subtitle")}
      sectionsLabel={t("sections")}
      basePath="/account"
      tabs={[
        {
          id: "appearance",
          label: t("tabs.appearance"),
          icon: <Palette size={16} />,
          content: <AppearanceSettings />,
        },
        {
          id: "account",
          label: t("tabs.account"),
          icon: <User size={16} />,
          content: <AccountSettings />,
        },
        {
          id: "notifications",
          label: t("tabs.notifications"),
          icon: <Bell size={16} />,
          content: <NotificationSettings />,
        },
      ]}
    />
  );
}

export default function AccountPage() {
  return (
    <Suspense>
      <AccountContent />
    </Suspense>
  );
}
