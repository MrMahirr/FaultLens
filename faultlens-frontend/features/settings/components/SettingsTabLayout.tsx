"use client";

import Link from "next/link";
import { useSearchParams } from "next/navigation";
import { useTranslations } from "next-intl";
import { PageHeader } from "@/shared/components/layout/PageHeader";

export interface SettingsTab {
  id: string;
  label: string;
  icon: React.ReactNode;
  content: React.ReactNode;
  /** Marks a section only administrators use (an ADMIN badge). */
  adminBadge?: boolean;
}

interface SettingsTabLayoutProps {
  title: string;
  subtitle: string;
  /** Address of the page; tabs link to `basePath?tab=<id>`. */
  basePath: string;
  sectionsLabel: string;
  tabs: SettingsTab[];
  /** Optional fallback tab id when `?tab=` is absent (defaults to `tabs[0]`). */
  defaultTab?: string;
}

/**
 * Tabbed settings page: the URL (`?tab=`) is the single source of truth for the open section, so
 * every section can be linked to. An unknown or missing tab opens the first one.
 */
export function SettingsTabLayout({
  title,
  subtitle,
  basePath,
  sectionsLabel,
  tabs,
  defaultTab,
}: SettingsTabLayoutProps) {
  const tCommon = useTranslations("common");
  const tabQuery = useSearchParams()?.get("tab") ?? null;
  const active =
    tabs.find((tab) => tab.id === tabQuery) ??
    (defaultTab ? tabs.find((tab) => tab.id === defaultTab) : undefined) ??
    tabs[0];

  return (
    <>
      <PageHeader title={title} description={subtitle} />

      <div className="@container">
        <div className="flex flex-col @2xl:flex-row gap-6">
          <nav className="@2xl:w-56 shrink-0" aria-label={sectionsLabel}>
            <ul className="flex @2xl:flex-col gap-0.5 overflow-x-auto m-0 p-0 list-none">
              {tabs.map((tab) => (
                <li key={tab.id}>
                  <Link
                    href={`${basePath}?tab=${tab.id}`}
                    replace
                    scroll={false}
                    className="nav whitespace-nowrap"
                    aria-current={active.id === tab.id ? "page" : undefined}
                  >
                    <span aria-hidden="true" className="inline-flex">
                      {tab.icon}
                    </span>
                    {tab.label}
                    {tab.adminBadge && (
                      <span
                        className="badge mono ol ml-auto text-[10px]"
                        title={tCommon("adminOnly")}
                      >
                        ADMIN
                      </span>
                    )}
                  </Link>
                </li>
              ))}
            </ul>
          </nav>

          <section
            className="flex-1 min-w-0 swA @container"
            key={active.id}
            aria-label={active.label}
          >
            {active.content}
          </section>
        </div>
      </div>
    </>
  );
}
