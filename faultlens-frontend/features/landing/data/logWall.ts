export type LogSeverity = "DEBUG" | "INFO" | "WARN" | "ERROR";

export interface LogWallRow {
  time: string;
  sev: LogSeverity;
  service: string;
  text: string;
  /** Marks the repeated timeout rows highlighted inside the lens. */
  isError?: boolean;
}

/**
 * Sample production log wall around the 02:14 payment-svc incident.
 * Kept static and untranslated because real log lines stay in their original form.
 * The four repeated error rows sit at indices 9..12 so the resting lens frames them cleanly.
 */
export const LOG_WALL_ROWS: readonly LogWallRow[] = [
  {
    time: "02:14:01.084",
    sev: "INFO",
    service: "gateway-svc",
    text: "GET /healthz 200 1ms upstream=ok",
  },
  {
    time: "02:14:02.319",
    sev: "DEBUG",
    service: "auth-svc",
    text: "jwt.verify kid=k-2026-04 subject=usr_88412 ok (2ms)",
  },
  {
    time: "02:14:03.741",
    sev: "INFO",
    service: "catalog-svc",
    text: "cache.hit key=sku:44912 ttl=284s",
  },
  {
    time: "02:14:05.118",
    sev: "INFO",
    service: "payment-svc",
    text: "POST /api/v1/payments/authorize order=ord_91820 201 84ms",
  },
  {
    time: "02:14:06.490",
    sev: "DEBUG",
    service: "metrics-agent",
    text: "scrape target=payment-svc:9090 series=412 duration=9ms",
  },
  {
    time: "02:14:07.822",
    sev: "INFO",
    service: "cart-svc",
    text: "cart.sync session=sess_3091a items=3 14ms",
  },
  {
    time: "02:14:09.015",
    sev: "INFO",
    service: "gateway-svc",
    text: "GET /healthz 200 1ms upstream=ok",
  },
  {
    time: "02:14:10.204",
    sev: "WARN",
    service: "payment-svc",
    text: "HikariPool-1 - pool utilization 10/10 active, 3 threads awaiting connection",
  },
  {
    time: "02:14:10.911",
    sev: "DEBUG",
    service: "auth-svc",
    text: "session.refresh tenant=tr-retail ok (4ms)",
  },
  {
    time: "02:14:11.402",
    sev: "ERROR",
    service: "payment-svc",
    text: "Connection is not available, timed out after 3000ms",
    isError: true,
  },
  {
    time: "02:14:12.189",
    sev: "ERROR",
    service: "payment-svc",
    text: "Connection is not available, timed out after 3000ms",
    isError: true,
  },
  {
    time: "02:14:13.004",
    sev: "ERROR",
    service: "payment-svc",
    text: "Connection is not available, timed out after 3000ms",
    isError: true,
  },
  {
    time: "02:14:13.876",
    sev: "ERROR",
    service: "payment-svc",
    text: "Connection is not available, timed out after 3000ms",
    isError: true,
  },
  {
    time: "02:14:14.512",
    sev: "WARN",
    service: "gateway-svc",
    text: "POST /api/v1/payments/authorize 504 3014ms upstream=payment-svc",
  },
  {
    time: "02:14:15.109",
    sev: "INFO",
    service: "catalog-svc",
    text: "cache.hit key=sku:10294 ttl=192s",
  },
  {
    time: "02:14:16.430",
    sev: "DEBUG",
    service: "metrics-agent",
    text: "scrape target=gateway-svc:9090 series=288 duration=6ms",
  },
  {
    time: "02:14:17.784",
    sev: "INFO",
    service: "gateway-svc",
    text: "GET /healthz 200 1ms upstream=ok",
  },
  {
    time: "02:14:19.045",
    sev: "DEBUG",
    service: "auth-svc",
    text: "jwt.verify kid=k-2026-04 subject=usr_41209 ok (2ms)",
  },
  {
    time: "02:14:20.312",
    sev: "INFO",
    service: "cart-svc",
    text: "cart.read session=sess_7782c items=1 5ms",
  },
  {
    time: "02:14:21.650",
    sev: "INFO",
    service: "shipping-svc",
    text: "rate.quote region=eu-central carrier=std 19ms",
  },
  {
    time: "02:14:22.903",
    sev: "DEBUG",
    service: "catalog-svc",
    text: "inventory.check warehouse=ist-01 ok (3ms)",
  },
  {
    time: "02:14:24.118",
    sev: "INFO",
    service: "gateway-svc",
    text: "GET /healthz 200 1ms upstream=ok",
  },
  {
    time: "02:14:25.492",
    sev: "DEBUG",
    service: "metrics-agent",
    text: "scrape target=cart-svc:9090 series=196 duration=5ms",
  },
  {
    time: "02:14:26.801",
    sev: "INFO",
    service: "auth-svc",
    text: "token.introspect active=true 3ms",
  },
  {
    time: "02:14:28.144",
    sev: "INFO",
    service: "catalog-svc",
    text: "cache.hit key=sku:77301 ttl=410s",
  },
  {
    time: "02:14:29.510",
    sev: "DEBUG",
    service: "gateway-svc",
    text: "keepalive.sweep closed=0 active=48",
  },
];

/** Indices of the first and last repeated error rows (used for the lens rest target). */
export const ERROR_ROW_START = 9;
export const ERROR_ROW_END = 12;
