/**
 * Backend API endpoint definitions.
 * Hiçbir feature dosyasında URL string'i olmayacak — sadece Endpoints.* kullanılır.
 */
// NEXT_PUBLIC_* values are inlined at build time. `||` (not `??`) so an empty
// value — e.g. a Docker build ARG that was not passed — falls back to the default.
const BASE = process.env.NEXT_PUBLIC_API_URL || "http://localhost:3500/api/v1";
const WS = process.env.NEXT_PUBLIC_WS_URL || "ws://localhost:3500/ws";
/** The API base without its /api/v1 suffix (OTLP is served at the root: /v1/logs). */
const API_ORIGIN = BASE.replace(/\/api\/v1\/?$/, "");

export const Endpoints = {
  // ── Auth ──────────────────────────────────────────────────
  AUTH: {
    CONFIG: `${BASE}/auth/config`,
    REGISTER: `${BASE}/auth/register`,
    VERIFY_EMAIL: `${BASE}/auth/verify-email`,
    RESEND_VERIFICATION: `${BASE}/auth/resend-verification`,
    REQUEST_EMAIL_VERIFICATION: `${BASE}/auth/email/verification`,
    CONFIRM_EMAIL: `${BASE}/auth/email/confirm`,
    CONFIRM_EMAIL_CHANGE: `${BASE}/auth/email/change/confirm`,
    PREVIEW_EMAIL_CHANGE: `${BASE}/auth/email/change/preview`,
    CANCEL_EMAIL_CHANGE: `${BASE}/auth/email/change/cancel`,
    PENDING_EMAIL: `${BASE}/auth/email/pending`,
    FORGOT_PASSWORD: `${BASE}/auth/forgot-password`,
    RESET_PASSWORD: `${BASE}/auth/reset-password`,
    PASSWORD_SETUP: `${BASE}/auth/password/setup`,
    LOGIN: `${BASE}/auth/login`,
    OAUTH_GOOGLE: `${BASE}/auth/oauth2/authorize/google`,
    REFRESH: `${BASE}/auth/refresh`,
    LOGOUT: `${BASE}/auth/logout`,
    REVOKE_ALL_SESSIONS: `${BASE}/auth/sessions/revoke-all`,
    PROFILE: `${BASE}/auth/profile`,
    CHANGE_PASSWORD: `${BASE}/auth/password`,
  },

  // ── Account (self-service identities & deletion, P11 / 15–17) ─
  ACCOUNT: {
    IDENTITIES: `${BASE}/account/identities`,
    IDENTITY_GOOGLE: `${BASE}/account/identities/google`,
    DELETE: `${BASE}/account/delete`,
    DELETE_CONFIRM: `${BASE}/account/delete/confirm`,
  },

  // ── Workspaces ────────────────────────────────────────────
  WORKSPACES: {
    LIST: `${BASE}/workspaces`,
    DETAIL: (id: number) => `${BASE}/workspaces/${id}`,
    PROJECTS: (id: number) => `${BASE}/workspaces/${id}/projects`,
  },

  // ── Projects (workspace OWNER/ADMIN manage them) ──────────
  PROJECTS: {
    DETAIL: (id: number) => `${BASE}/projects/${id}`,
  },

  // ── Logs ──────────────────────────────────────────────────
  LOGS: {
    LIST: `${BASE}/logs`,
    DETAIL: (id: number) => `${BASE}/logs/${id}`,
    CONTEXT: (id: number) => `${BASE}/logs/${id}/context`,
    GROUPS: `${BASE}/logs/groups`,
    GROUP: (groupId: number) => `${BASE}/logs/groups/${groupId}`,
    GROUP_ENTRIES: (groupId: number) => `${BASE}/logs/groups/${groupId}/entries`,
    GROUP_EVENTS: (groupId: number) => `${BASE}/logs/groups/${groupId}/events`,
    GROUP_ASSIGNEE: (groupId: number) => `${BASE}/logs/groups/${groupId}/assignee`,
    GROUP_ASSIGNEES: `${BASE}/logs/groups/assignees`,
    GROUP_COMMENTS: (groupId: number) => `${BASE}/logs/groups/${groupId}/comments`,
    GROUP_COMMENT: (groupId: number, commentId: number) =>
      `${BASE}/logs/groups/${groupId}/comments/${commentId}`,
    GROUP_MERGE: (groupId: number) => `${BASE}/logs/groups/${groupId}/merge`,
    GROUP_UNMERGE: (groupId: number) => `${BASE}/logs/groups/${groupId}/unmerge`,
    STATS: `${BASE}/logs/stats`,
  },

  // ── Sources ───────────────────────────────────────────────
  SOURCES: {
    LIST: `${BASE}/sources`,
    DETAIL: (id: number) => `${BASE}/sources/${id}`,
    CREATE: `${BASE}/sources`,
    TEST: (id: number) => `${BASE}/sources/${id}/test`,
    TEST_CONFIG: `${BASE}/sources/test-config`,
    ENABLE: (id: number) => `${BASE}/sources/${id}/enable`,
    DISABLE: (id: number) => `${BASE}/sources/${id}/disable`,
  },

  // ── Alarms ────────────────────────────────────────────────
  ALARMS: {
    LIST: `${BASE}/alarms`,
    STATS: `${BASE}/alarms/stats`,
    ACK: (id: number) => `${BASE}/alarms/${id}/ack`,
    RESOLVE: (id: number) => `${BASE}/alarms/${id}/resolve`,
    DELETE: (id: number) => `${BASE}/alarms/${id}`,
    RULES: `${BASE}/alarms/rules`,
    RULE: (id: number) => `${BASE}/alarms/rules/${id}`,
    RULE_ENABLE: (id: number) => `${BASE}/alarms/rules/${id}/enable`,
    RULE_DISABLE: (id: number) => `${BASE}/alarms/rules/${id}/disable`,
  },

  // ── Platform (global ADMIN only: ROLE_PLATFORM_ADMIN) ────
  PLATFORM: {
    SETTINGS: `${BASE}/platform/settings`,
    USERS: {
      LIST: `${BASE}/platform/users`,
      DETAIL: (id: number) => `${BASE}/platform/users/${id}`,
      ROLE: (id: number) => `${BASE}/platform/users/${id}/role`,
      RESET_PASSWORD: (id: number) => `${BASE}/platform/users/${id}/reset-password`,
    },
  },

  // ── Analyses ──────────────────────────────────────────────
  ANALYSES: {
    LIST: `${BASE}/analyses`,
    DETAIL: (id: number) => `${BASE}/analyses/${id}`,
    TRIGGER: (groupId: number) => `${BASE}/analyses/trigger/${groupId}`,
    DELETE_HISTORY: `${BASE}/analyses`,
  },

  // ── Deployments ───────────────────────────────────────────
  DEPLOYMENTS: {
    LIST: `${BASE}/deployments`,
    CREATE: `${BASE}/deployments`,
  },

  // ── Settings ──────────────────────────────────────────────
  SETTINGS: {
    NOTIFICATIONS: `${BASE}/settings/notifications`,
    /** The instance default language: readable by every signed-in user. */
    LANGUAGE: `${BASE}/settings/language`,
    TEST: {
      SLACK: `${BASE}/settings/notifications/test/slack`,
      EMAIL: `${BASE}/settings/notifications/test/email`,
      PUSH: `${BASE}/settings/notifications/test/push`,
      WEBHOOK: `${BASE}/settings/notifications/test/webhook`,
    },
  },

  // ── Ingest (P10 / 1.2, called by applications with a logs:ingest key) ──
  INGEST: {
    JSON: `${BASE}/ingest/logs`,
    /** OTLP/HTTP base: the OpenTelemetry Collector appends /v1/logs itself. */
    OTLP_BASE: API_ORIGIN,
    OTLP_LOGS: `${API_ORIGIN}/v1/logs`,
  },

  // ── API keys (P10 / 1.1, ADMIN only) ──────────────────────
  API_KEYS: {
    LIST: `${BASE}/api-keys`,
    DETAIL: (id: number) => `${BASE}/api-keys/${id}`,
  },

  // ── WebSocket ─────────────────────────────────────────────
  WS: {
    LOGS: `${WS}/logs`,
  },
} as const;
