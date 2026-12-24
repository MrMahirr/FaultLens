export type StoryStepKey = "lines" | "group" | "deploy" | "cause" | "notify";

export interface StoryStepMeta {
  key: StoryStepKey;
  time: string;
}

export const INCIDENT_SERVICE = "payment-svc";

export const STORY_STEPS: readonly StoryStepMeta[] = [
  { key: "lines", time: "02:14" },
  { key: "group", time: "02:15" },
  { key: "deploy", time: "02:19" },
  { key: "cause", time: "02:20" },
  { key: "notify", time: "02:21" },
] as const;

export interface RawLogEntry {
  time: string;
  level: "INFO" | "WARN" | "ERROR";
  message: string;
}

export const INCIDENT_TOTAL_LINES = 1284;

export const RAW_LOG_ROWS: readonly RawLogEntry[] = [
  { time: "02:14:01.104", level: "INFO", message: "POST /v1/charges req_9f2a 200 41ms" },
  {
    time: "02:14:02.318",
    level: "ERROR",
    message: "Connection is not available, timed out after 3000ms",
  },
  { time: "02:14:02.341", level: "WARN", message: "stripe-proxy did not answer in 3000 ms" },
  {
    time: "02:14:03.009",
    level: "ERROR",
    message: "Connection is not available, timed out after 3000ms",
  },
  { time: "02:14:03.112", level: "INFO", message: "GET /healthz 200 2ms pool=10/10" },
  {
    time: "02:14:03.487",
    level: "ERROR",
    message: "Connection is not available, timed out after 3000ms",
  },
  { time: "02:14:04.015", level: "WARN", message: "Circuit breaker opened for stripe-proxy" },
  {
    time: "02:14:04.229",
    level: "ERROR",
    message: "Connection is not available, timed out after 3000ms",
  },
  { time: "02:14:04.603", level: "WARN", message: "stripe-proxy did not answer in 3000 ms" },
  {
    time: "02:14:05.088",
    level: "ERROR",
    message: "Connection is not available, timed out after 3000ms",
  },
  {
    time: "02:14:05.412",
    level: "ERROR",
    message: "Connection is not available, timed out after 3000ms",
  },
  { time: "02:14:05.901", level: "INFO", message: "POST /v1/refunds req_9f3c 503 3004ms" },
  {
    time: "02:14:06.190",
    level: "ERROR",
    message: "Connection is not available, timed out after 3000ms",
  },
  { time: "02:14:06.512", level: "WARN", message: "stripe-proxy did not answer in 3000 ms" },
  {
    time: "02:14:07.004",
    level: "ERROR",
    message: "Connection is not available, timed out after 3000ms",
  },
] as const;

export interface ErrorGroupItem {
  id: string;
  message: string;
  severity: "ERROR" | "WARN";
  count: number;
  isNew: boolean;
  weight: "primary" | "secondary" | "tertiary";
}

// Sum of counts equals INCIDENT_TOTAL_LINES (1196 + 71 + 17 = 1284).
export const ERROR_GROUPS: readonly ErrorGroupItem[] = [
  {
    id: "pool-timeout",
    message: "Connection is not available, request timed out",
    severity: "ERROR",
    count: 1196,
    isNew: true,
    weight: "primary",
  },
  {
    id: "stripe-timeout",
    message: "stripe-proxy did not answer in 3000 ms",
    severity: "WARN",
    count: 71,
    isNew: false,
    weight: "secondary",
  },
  {
    id: "circuit-breaker",
    message: "Circuit breaker opened for stripe-proxy",
    severity: "WARN",
    count: 17,
    isNew: false,
    weight: "tertiary",
  },
] as const;

export interface DeployBarPoint {
  minute: string;
  value: number;
  isSpike: boolean;
}

// 30 minutes (01:50 to 02:19): quiet before v2.14.0 at 02:12 (index 22), two quiet bars, then spike.
export const DEPLOY_RELEASE_INDEX = 22;

export const DEPLOY_SERIES: readonly DeployBarPoint[] = [
  { minute: "01:50", value: 1, isSpike: false },
  { minute: "01:51", value: 0, isSpike: false },
  { minute: "01:52", value: 1, isSpike: false },
  { minute: "01:53", value: 2, isSpike: false },
  { minute: "01:54", value: 0, isSpike: false },
  { minute: "01:55", value: 1, isSpike: false },
  { minute: "01:56", value: 0, isSpike: false },
  { minute: "01:57", value: 1, isSpike: false },
  { minute: "01:58", value: 2, isSpike: false },
  { minute: "01:59", value: 0, isSpike: false },
  { minute: "02:00", value: 1, isSpike: false },
  { minute: "02:01", value: 1, isSpike: false },
  { minute: "02:02", value: 0, isSpike: false },
  { minute: "02:03", value: 2, isSpike: false },
  { minute: "02:04", value: 1, isSpike: false },
  { minute: "02:05", value: 0, isSpike: false },
  { minute: "02:06", value: 1, isSpike: false },
  { minute: "02:07", value: 1, isSpike: false },
  { minute: "02:08", value: 0, isSpike: false },
  { minute: "02:09", value: 2, isSpike: false },
  { minute: "02:10", value: 1, isSpike: false },
  { minute: "02:11", value: 0, isSpike: false },
  { minute: "02:12", value: 1, isSpike: false },
  { minute: "02:13", value: 2, isSpike: false },
  { minute: "02:14", value: 52, isSpike: true },
  { minute: "02:15", value: 78, isSpike: true },
  { minute: "02:16", value: 94, isSpike: true },
  { minute: "02:17", value: 88, isSpike: true },
  { minute: "02:18", value: 100, isSpike: true },
  { minute: "02:19", value: 92, isSpike: true },
] as const;

export const CAUSE_DIFF = {
  removed: "- maximum-pool-size: 50",
  added: "+ maximum-pool-size: 10",
  confidence: 0.87,
} as const;

export type NotifyChannel =
  { id: string; translationKey: "inApp" | "email" } | { id: string; label: string };

export const NOTIFY_CHANNELS: readonly NotifyChannel[] = [
  { id: "in-app", translationKey: "inApp" },
  { id: "slack", label: "Slack" },
  { id: "email", translationKey: "email" },
  { id: "webhook", label: "Webhook" },
] as const;
