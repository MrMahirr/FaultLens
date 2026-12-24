import type { APIRequestContext } from "@playwright/test";
import { E2E_BASE_URL, E2E_MAILPIT_URL } from "./env";

interface MailpitSearchSummary {
  ID: string;
  Subject: string;
  Created: string;
  To?: Array<{ Address: string }>;
}

interface MailpitSearchResponse {
  messages?: MailpitSearchSummary[];
}

export interface MailpitMessage {
  ID: string;
  Subject: string;
  Text: string;
  HTML: string;
  Created: string;
}

export interface WaitForMailOptions {
  /** Only match messages whose body contains this substring (e.g. `/verify-email#token=`). */
  contains?: string;
  /** Ignore messages created before this timestamp (ms since epoch). */
  afterMs?: number;
  /** Maximum wait time in milliseconds (default 20s). */
  timeoutMs?: number;
}

const POLL_INTERVAL_MS = 250;

function sleep(ms: number): Promise<void> {
  return new Promise((resolve) => setTimeout(resolve, ms));
}

function decodeHtmlEntities(raw: string): string {
  return raw.replaceAll("&amp;", "&");
}

/**
 * Lightweight client for Mailpit's HTTP API (`http://127.0.0.1:8025/api/v1`) used in dev/E2E to
 * read verification and invitation links without clicking through an inbox UI.
 */
export class MailpitClient {
  constructor(
    private readonly request: APIRequestContext,
    private readonly baseUrl: string = E2E_MAILPIT_URL,
  ) {}

  async waitForMessage(
    recipient: string,
    options: WaitForMailOptions = {},
  ): Promise<MailpitMessage> {
    const timeoutMs = options.timeoutMs ?? 20_000;
    const deadline = Date.now() + timeoutMs;
    const query = encodeURIComponent(`to:${recipient}`);

    while (Date.now() < deadline) {
      const searchRes = await this.request.get(`${this.baseUrl}/api/v1/search?query=${query}`);
      if (searchRes.ok()) {
        const body = (await searchRes.json()) as MailpitSearchResponse;
        const candidates = body.messages ?? [];
        for (const summary of candidates) {
          if (options.afterMs !== undefined) {
            const createdMs = Date.parse(summary.Created);
            if (!Number.isNaN(createdMs) && createdMs < options.afterMs - 2_000) {
              continue;
            }
          }
          const detailRes = await this.request.get(`${this.baseUrl}/api/v1/message/${summary.ID}`);
          if (!detailRes.ok()) continue;
          const message = (await detailRes.json()) as MailpitMessage;
          const haystack = `${message.Text}\n${decodeHtmlEntities(message.HTML)}`;
          if (!options.contains || haystack.includes(options.contains)) {
            return message;
          }
        }
      }
      await sleep(POLL_INTERVAL_MS);
    }

    throw new Error(
      `Timed out waiting for mail to ${recipient}` +
        (options.contains ? ` containing "${options.contains}"` : ""),
    );
  }

  /**
   * Extracts a link matching `pathPrefix` (e.g. `/verify-email` or `/invite`) and rewrites its
   * origin to `E2E_BASE_URL` so the link always opens against the configured Playwright target.
   */
  extractLink(message: MailpitMessage, pathPrefix: string): string {
    const escapedPath = pathPrefix.replace(/[.*+?^${}()|[\]\\]/g, "\\$&");
    const pattern = new RegExp(`https?://[^\\s"'<>]+${escapedPath}[^\\s"'<>]*`);
    const textMatch = pattern.exec(message.Text);
    const htmlMatch = pattern.exec(decodeHtmlEntities(message.HTML));
    const raw = textMatch?.[0] ?? htmlMatch?.[0];
    if (!raw) {
      throw new Error(`No link matching "${pathPrefix}" found in message "${message.Subject}"`);
    }
    const parsed = new URL(raw);
    const target = new URL(E2E_BASE_URL);
    parsed.protocol = target.protocol;
    parsed.host = target.host;
    return parsed.toString();
  }

  /** Reads `#token=...` from a verification or invitation URL extracted from mail. */
  extractHashToken(link: string): string {
    const hash = new URL(link).hash;
    const token = new URLSearchParams(hash.startsWith("#") ? hash.slice(1) : hash).get("token");
    if (!token) {
      throw new Error(`No #token=... found in URL: ${link}`);
    }
    return token;
  }
}
