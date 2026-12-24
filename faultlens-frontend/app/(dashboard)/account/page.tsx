"use client";

import { Suspense } from "react";
import { useSearchParams } from "next/navigation";
import { useTranslations } from "next-intl";
import { Palette, User, Bell, RotateCcw } from "lucide-react";
import { AppearanceSettings } from "@/features/settings/components/AppearanceSettings";
import { AccountSettings } from "@/features/settings/components/AccountSettings";
import { NotificationSettings } from "@/features/settings/components/NotificationSettings";
import { SettingsTabLayout } from "@/features/settings/components/SettingsTabLayout";
import { DeletedWorkspacesSection } from "@/features/workspaces/components/DeletedWorkspacesSection";

/** Personal settings: how the app looks for you, who you are, how you are notified. */
function AccountContent() {
  const t = useTranslations("account");
  const searchParams = useSearchParams();
  const linked = searchParams?.get("linked");

  return (
    <SettingsTabLayout
      title={t("title")}
      subtitle={t("subtitle")}
      sectionsLabel={t("sections")}
      basePath="/account"
      defaultTab={linked === "google" ? "account" : undefined}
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
        {
          id: "deleted-workspaces",
          label: t("tabs.deletedWorkspaces"),
          icon: <RotateCcw size={16} />,
          content: <DeletedWorkspacesSection />,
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
