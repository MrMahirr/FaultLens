import type { Locale } from "@/i18n/config";

import trCommon from "./tr/common.json";
import trShell from "./tr/shell.json";
import trAlarms from "./tr/alarms.json";
import trLogs from "./tr/logs.json";
import trAnalyses from "./tr/analyses.json";
import trDashboard from "./tr/dashboard.json";
import trSources from "./tr/sources.json";
import trDeployments from "./tr/deployments.json";
import trSettings from "./tr/settings.json";
import trApiKeys from "./tr/apiKeys.json";
import trAuth from "./tr/auth.json";
import trLanding from "./tr/landing.json";
import trWorkspaces from "./tr/workspaces.json";
import trAccount from "./tr/account.json";
import trPlatform from "./tr/platform.json";
import trMembers from "./tr/members.json";
import trHelp from "./tr/help.json";

import enCommon from "./en/common.json";
import enShell from "./en/shell.json";
import enAlarms from "./en/alarms.json";
import enLogs from "./en/logs.json";
import enAnalyses from "./en/analyses.json";
import enDashboard from "./en/dashboard.json";
import enSources from "./en/sources.json";
import enDeployments from "./en/deployments.json";
import enSettings from "./en/settings.json";
import enApiKeys from "./en/apiKeys.json";
import enAuth from "./en/auth.json";
import enLanding from "./en/landing.json";
import enWorkspaces from "./en/workspaces.json";
import enAccount from "./en/account.json";
import enPlatform from "./en/platform.json";
import enMembers from "./en/members.json";
import enHelp from "./en/help.json";

/**
 * UI messages per locale, one JSON file per area (messages/<locale>/<area>.json); each file
 * holds one or more top-level namespaces. Turkish is the reference: `Messages` is its type,
 * so tsc rejects unknown keys, and messages.test.ts keeps the English tree identical.
 */
const tr = {
  ...trCommon,
  ...trShell,
  ...trAlarms,
  ...trLogs,
  ...trAnalyses,
  ...trDashboard,
  ...trSources,
  ...trDeployments,
  ...trSettings,
  ...trApiKeys,
  ...trAuth,
  ...trLanding,
  ...trWorkspaces,
  ...trAccount,
  ...trPlatform,
  ...trMembers,
  ...trHelp,
};
const en = {
  ...enCommon,
  ...enShell,
  ...enAlarms,
  ...enLogs,
  ...enAnalyses,
  ...enDashboard,
  ...enSources,
  ...enDeployments,
  ...enSettings,
  ...enApiKeys,
  ...enAuth,
  ...enLanding,
  ...enWorkspaces,
  ...enAccount,
  ...enPlatform,
  ...enMembers,
  ...enHelp,
};

export type Messages = typeof tr;

export const MESSAGES: Record<Locale, Messages> = { tr, en };
