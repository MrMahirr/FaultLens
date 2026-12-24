"use client";

import { useEffect } from "react";
import { useTranslations } from "next-intl";
import { motion } from "framer-motion";
import { useAuthStore } from "@/features/auth/store/auth.store";
import { useProfileQuery } from "@/features/auth/api/useProfile";
import { useMotionAllowed } from "@/shared/hooks/useMotionAllowed";
import { AccountProfileCard } from "./AccountProfileCard";
import { AccountLanguageCard } from "./AccountLanguageCard";
import { AccountPasswordCard } from "./AccountPasswordCard";
import { AccountIdentitiesCard } from "./AccountIdentitiesCard";
import { AccountSessionsCard } from "./AccountSessionsCard";
import { AccountDangerZoneCard } from "./AccountDangerZoneCard";

const SECTION_TRANSITION = { duration: 0.18, ease: [0.2, 0, 0, 1] as const };

/**
 * Account tab of `/account`: composes six focused Instrument cards for personal details,
 * language preference, password / password setup, connected accounts (Google), active sessions,
 * and the danger zone (permanent account deletion).
 */
export function AccountSettings() {
  const t = useTranslations("settings.account");
  const motionAllowed = useMotionAllowed();
  const user = useAuthStore((state) => state.user);
  const updateUser = useAuthStore((state) => state.updateUser);

  const profileQuery = useProfileQuery();
  const profile = profileQuery.data;
  const isProfileLoading = profileQuery.isLoading;

  const fallbackUsername = user?.username ?? "";
  const fallbackEmail = user?.email ?? "";
  const effectiveUsername = profile?.username ?? fallbackUsername;
  const hasPassword = profile?.hasPassword ?? true;

  // Keep the auth store aligned with the fetched profile (if the API is unavailable, store values remain).
  useEffect(() => {
    if (profile) {
      updateUser({ username: profile.username, email: profile.email ?? undefined });
    }
  }, [profile, updateUser]);

  const cardMotion = (index: number) =>
    motionAllowed
      ? {
          initial: { opacity: 0, y: 6 },
          animate: { opacity: 1, y: 0 },
          transition: { ...SECTION_TRANSITION, delay: index * 0.03 },
        }
      : {
          initial: false as const,
          animate: { opacity: 1, y: 0 },
          transition: { duration: 0 },
        };

  return (
    <div className="@container stack gap-5">
      <header>
        <h2 className="h2">{t("title")}</h2>
        <p className="small t3 mt-1">{t("subtitle")}</p>
      </header>

      <div className="grid grid-cols-1 @md:grid-cols-2 gap-4 items-start">
        <motion.div {...cardMotion(0)} className="min-w-0">
          <AccountProfileCard
            profile={profile}
            fallbackUsername={fallbackUsername}
            fallbackEmail={fallbackEmail}
            isLoading={isProfileLoading}
          />
        </motion.div>

        <motion.div {...cardMotion(1)} className="min-w-0">
          <AccountPasswordCard
            profile={profile}
            fallbackUsername={fallbackUsername}
            isLoading={isProfileLoading}
          />
        </motion.div>
      </div>

      <motion.div {...cardMotion(2)}>
        <AccountLanguageCard />
      </motion.div>

      <motion.div {...cardMotion(3)}>
        <AccountIdentitiesCard />
      </motion.div>

      <motion.div {...cardMotion(4)}>
        <AccountSessionsCard />
      </motion.div>

      <motion.div {...cardMotion(5)}>
        <AccountDangerZoneCard
          username={effectiveUsername}
          hasPassword={hasPassword}
          isLoading={isProfileLoading}
        />
      </motion.div>
    </div>
  );
}
