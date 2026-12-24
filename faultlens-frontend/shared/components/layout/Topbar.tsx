"use client";

import { Fragment } from "react";
import Link from "next/link";
import { usePathname, useRouter } from "next/navigation";
import { useTranslations } from "next-intl";
import { Menu, LogOut, User, Bell } from "lucide-react";
import { revokeSession } from "@/shared/api/session";
import { useUIStore } from "@/shared/store/ui.store";
import { Dropdown } from "@/shared/components/ui/Dropdown";
import { LocaleSync } from "@/shared/components/layout/LocaleSync";
import { LanguageMenu, ThemeMenu } from "@/shared/components/layout/PreferenceMenus";
import { useAuthStore } from "@/features/auth/store/auth.store";
import { useLocalePreference } from "@/features/auth/hooks/useLocalePreference";
import { clearLocalSession } from "@/features/auth/lib/localSession";
import { useAlarmStatsQuery } from "@/features/alarms/api/useAlarmsQuery";
import { ProjectSwitcher } from "@/features/workspaces/components/ProjectSwitcher";
import { WorkspaceSwitcher } from "@/features/workspaces/components/WorkspaceSwitcher";
import {
  safeDecodeURIComponent,
  stripProjectPrefix,
  useOptionalProject,
  useProjectPath,
} from "@/features/workspaces/hooks/useProject";

/* ── Breadcrumb ────────────────────────────────────────────── */

const SECTION_KEYS = {
  dashboard: "dashboard",
  logs: "logs",
  sources: "sources",
  analyses: "analyses",
  deployments: "deployments",
  alarms: "alarms",
  account: "account",
  platform: "platform",
  "api-keys": "apiKeys",
} as const;

type Crumb = { label: string; href?: string; mono?: boolean };

/** `/w/{workspace}/settings…`: no project, so stripProjectPrefix leaves it whole. */
const WORKSPACE_SETTINGS_RE = /^\/w\/[^/]+\/settings(?:\/|$)/;

/** `/w/{workspace}`: a workspace's own page (where a member without a project lands). */
const WORKSPACE_HOME_RE = /^\/w\/[^/]+\/?$/;

/* ── Component ─────────────────────────────────────────────── */

function Topbar() {
  const t = useTranslations("shell");
  const tNav = useTranslations("nav");
  const tLogs = useTranslations("logs");
  const pathname = usePathname() ?? "/dashboard";
  const router = useRouter();
  const mobileNavOpen = useUIStore((state) => state.mobileNavOpen);
  const setMobileNavOpen = useUIStore((state) => state.setMobileNavOpen);
  const user = useAuthStore((state) => state.user);
  const { select: selectLocale } = useLocalePreference();
  const activeProject = useOptionalProject();
  const projectPath = useProjectPath();
  const { data: alarmStats } = useAlarmStatsQuery({ enabled: activeProject !== null });
  const activeAlarms = activeProject ? (alarmStats?.active ?? 0) : 0;

  const { sectionPath } = stripProjectPrefix(pathname);
  const workspacePage = WORKSPACE_SETTINGS_RE.test(pathname)
    ? "workspaceSettings"
    : WORKSPACE_HOME_RE.test(pathname)
      ? "workspaceHome"
      : null;
  const [, section, ...rest] = workspacePage ? ["", workspacePage] : sectionPath.split("/");
  const sectionKey = workspacePage ?? SECTION_KEYS[section as keyof typeof SECTION_KEYS];
  const sectionHref = projectPath(`/${section}`);

  /** Segments under the section: known ones are translated, ids stay raw (`#3` for groups). */
  const trail: Crumb[] = [];
  for (let i = 0; i < rest.length; i++) {
    const segment = safeDecodeURIComponent(rest[i]);
    if (section === "logs" && i === 0 && segment === "groups") {
      trail.push({ label: tLogs("nav.groups"), href: projectPath("/logs/groups") });
    } else if (section === "logs" && rest[0] === "groups" && i === 1 && /^\d+$/.test(segment)) {
      trail.push({ label: `#${segment}`, mono: true });
    } else {
      trail.push({ label: rest.slice(i).map(safeDecodeURIComponent).join("/"), mono: true });
      break;
    }
  }

  const handleUserMenu = (value: string) => {
    if (value === "profile") router.push("/account?tab=account");
    if (value === "logout") {
      revokeSession();
      clearLocalSession();
      // Full reload: drops in-memory query caches and sockets of the signed-out user.
      window.location.assign("/login");
    }
  };

  return (
    <header className="topbar sticky top-0 z-30 bg-bg-primary/90 backdrop-blur-md">
      <LocaleSync />

      <div className="flex items-center gap-2 min-w-0">
        <button
          type="button"
          onClick={() => setMobileNavOpen(true)}
          className="btn btn-ghost btn-sm btn-icon lg:hidden"
          aria-label={t("toggleMenu")}
          aria-controls="app-sidebar"
          aria-expanded={mobileNavOpen}
        >
          <Menu size={16} aria-hidden="true" />
        </button>

        <WorkspaceSwitcher />
        <span className="hidden md:inline t4" aria-hidden="true">
          /
        </span>
        <ProjectSwitcher />

        <nav aria-label={t("breadcrumb")} className="crumbs min-w-0">
          <span className="hidden sm:inline" aria-hidden="true">
            /
          </span>
          {sectionKey ? (
            trail.length > 0 ? (
              <>
                <Link href={sectionHref}>{tNav(sectionKey)}</Link>
                {trail.map((crumb, i) => (
                  <Fragment key={i}>
                    <span aria-hidden="true">/</span>
                    {i === trail.length - 1 ? (
                      <b aria-current="page" className={crumb.mono ? "mono truncate" : "truncate"}>
                        {crumb.label}
                      </b>
                    ) : (
                      <Link href={crumb.href ?? sectionHref}>{crumb.label}</Link>
                    )}
                  </Fragment>
                ))}
              </>
            ) : (
              <b aria-current="page" className="truncate">
                {tNav(sectionKey)}
              </b>
            )
          ) : (
            <b aria-current="page" className="truncate">
              {section}
            </b>
          )}
        </nav>
      </div>

      <div className="flex items-center gap-1">
        <LanguageMenu onSelectLocale={(next) => void selectLocale(next)} />
        <ThemeMenu />

        {/* Alarms */}
        <Link
          href={projectPath("/alarms")}
          className="btn btn-ghost btn-sm btn-icon relative"
          aria-label={activeAlarms > 0 ? t("activeAlarms", { count: activeAlarms }) : t("alarms")}
        >
          <Bell size={16} aria-hidden="true" />
          {activeAlarms > 0 && (
            <span
              className="dot absolute top-1.5 right-1.5 w-1.5 h-1.5 bg-critical"
              aria-hidden="true"
            />
          )}
        </Link>

        {/* User */}
        <Dropdown
          label={t("userMenu")}
          trigger={
            <button
              type="button"
              className="btn btn-ghost btn-sm gap-2 pl-1"
              aria-label={t("userMenu")}
            >
              <span className="avatar w-6 h-6 text-[10px]" aria-hidden="true">
                {(user?.username ?? "?").slice(0, 1).toUpperCase()}
              </span>
              <span className="hidden md:inline small t2">{user?.username}</span>
            </button>
          }
          items={[
            { label: t("profile"), value: "profile", icon: <User size={14} /> },
            { label: t("logout"), value: "logout", icon: <LogOut size={14} />, danger: true },
          ]}
          onSelect={handleUserMenu}
        />
      </div>
    </header>
  );
}

export { Topbar };
