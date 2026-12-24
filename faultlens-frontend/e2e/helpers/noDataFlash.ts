import { expect, type Page, type Response } from "@playwright/test";
import { E2E_API_URL } from "./env";

export interface DomSecretHit {
  secret: string;
  url: string;
  phase: string;
}

export interface ApiSecretHit {
  secret: string;
  url: string;
  status: number;
}

export interface SecretLeakHits {
  /** Hits recorded live by the injected init script (MutationObserver / load hooks). */
  recordedDomHits: DomSecretHit[];
  /** Combined DOM hits (init-script hits plus final snapshot), checked by `assertNoLeaks`. */
  domHits: DomSecretHit[];
  /** Hits recorded by the `page.on("response")` listener on 2xx JSON API responses. */
  apiHits: ApiSecretHit[];
}

export interface SecretLeakGuard {
  /** Waits for in-flight API response checks and returns all recorded DOM and API hits. */
  collectHits(): Promise<SecretLeakHits>;
  /** Waits for in-flight API response checks and asserts zero DOM flashes or API leaks. */
  assertNoLeaks(contextLabel?: string): Promise<void>;
  /**
   * Positive-control assertion: proves the guard recorded a hit for `secret` in both the
   * injected init-script DOM observer and the 2xx JSON API response listener.
   */
  expectHit(secret: string, contextLabel?: string): Promise<void>;
  /** Detaches the response listener; call before closing the page or context. */
  dispose(): void;
}

const DEFAULT_API_ORIGIN = new URL(E2E_API_URL).origin;

/**
 * Guards a Playwright `Page` against cross-tenant or post-delete data leaks:
 * 1. Injects a `MutationObserver` via `page.addInitScript` from navigation start that observes
 *    every text mutation, added DOM node, `<title>`, and input value, recording any match against
 *    `secrets` on `window.__flSecretLeakHits` (catching transient data flashes even if the UI
 *    subsequently redirects or switches to a 404 screen).
 * 2. Listens to `page.on("response")` for 2xx JSON responses from the backend API origin and
 *    records any response body containing any secret.
 *
 * Install before navigating, then call `assertNoLeaks()` after each navigation.
 */
export async function installSecretLeakGuard(
  page: Page,
  secrets: string[],
  options?: { apiOrigin?: string },
): Promise<SecretLeakGuard> {
  const needles = secrets.filter((s) => s.length > 0);
  const apiOrigin = options?.apiOrigin ?? DEFAULT_API_ORIGIN;
  const apiHits: ApiSecretHit[] = [];
  const pendingBodyChecks = new Set<Promise<void>>();
  let disposed = false;

  await page.addInitScript((watchedSecrets: string[]) => {
    interface Hit {
      secret: string;
      url: string;
      phase: string;
    }
    const win = window as unknown as { __flSecretLeakHits?: Hit[] };
    const hits: Hit[] = (win.__flSecretLeakHits = win.__flSecretLeakHits ?? []);
    const seen = new Set<string>();

    const record = (secret: string, phase: string) => {
      const key = `${phase}:${secret}:${window.location.href}`;
      if (seen.has(key)) return;
      seen.add(key);
      hits.push({ secret, url: window.location.href, phase });
    };

    const scanText = (text: string | null | undefined, phase: string) => {
      if (!text) return;
      for (const secret of watchedSecrets) {
        if (text.includes(secret)) {
          record(secret, phase);
        }
      }
    };

    const isIgnoredElement = (el: Element | null): boolean => {
      if (!el) return false;
      const tag = el.tagName;
      return tag === "SCRIPT" || tag === "STYLE" || tag === "NOSCRIPT";
    };

    const scanSubtree = (root: Node, phase: string) => {
      if (root.nodeType === Node.TEXT_NODE) {
        if (!isIgnoredElement(root.parentElement)) {
          scanText(root.textContent, phase);
        }
        return;
      }
      if (root.nodeType !== Node.ELEMENT_NODE) return;
      const element = root as Element;
      if (isIgnoredElement(element)) return;

      if (element instanceof HTMLInputElement || element instanceof HTMLTextAreaElement) {
        scanText(element.value, phase);
      }

      const walker = document.createTreeWalker(element, NodeFilter.SHOW_TEXT);
      let current: Node | null = walker.nextNode();
      while (current) {
        if (!isIgnoredElement(current.parentElement)) {
          scanText(current.textContent, phase);
        }
        current = walker.nextNode();
      }
    };

    const observer = new MutationObserver((mutations) => {
      for (const mutation of mutations) {
        if (mutation.type === "characterData") {
          if (!isIgnoredElement(mutation.target.parentElement)) {
            scanText(mutation.target.textContent, "characterData");
          }
        } else if (mutation.type === "childList") {
          for (const node of mutation.addedNodes) {
            scanSubtree(node, "mutation");
          }
        }
      }
    });

    observer.observe(document, {
      childList: true,
      subtree: true,
      characterData: true,
    });

    const scanDocument = (phase: string) => {
      scanText(document.title, phase);
      if (document.body) {
        scanText(document.body.innerText, phase);
      }
    };

    if (document.readyState === "loading") {
      document.addEventListener("DOMContentLoaded", () => scanDocument("DOMContentLoaded"), {
        once: true,
      });
    } else {
      scanDocument("init");
    }
    window.addEventListener("load", () => scanDocument("load"), { once: true });
  }, needles);

  const onResponse = (response: Response) => {
    if (disposed) return;
    let url: URL;
    try {
      url = new URL(response.url());
    } catch {
      return;
    }
    if (url.origin !== apiOrigin) return;
    const status = response.status();
    if (status < 200 || status >= 300) return;
    const contentType = (response.headers()["content-type"] ?? "").toLowerCase();
    if (!contentType.includes("json")) return;

    const check = (async () => {
      try {
        const body = await response.text();
        for (const secret of needles) {
          if (body.includes(secret)) {
            apiHits.push({ secret, url: response.url(), status });
          }
        }
      } catch {
        // Ignore aborted or closed response bodies during navigation/teardown.
      }
    })();

    pendingBodyChecks.add(check);
    void check.finally(() => {
      pendingBodyChecks.delete(check);
    });
  };

  page.on("response", onResponse);

  const collectHits = async (): Promise<SecretLeakHits> => {
    await Promise.allSettled([...pendingBodyChecks]);
    const domSnapshot = await page.evaluate(() => {
      const win = window as unknown as { __flSecretLeakHits?: DomSecretHit[] };
      return {
        recorded: win.__flSecretLeakHits ?? [],
        bodyText: document.body?.innerText ?? "",
        title: document.title,
        href: window.location.href,
      };
    });

    const recordedDomHits: DomSecretHit[] = [...domSnapshot.recorded];
    const domHits: DomSecretHit[] = [...recordedDomHits];
    for (const secret of needles) {
      if (domSnapshot.title.includes(secret) || domSnapshot.bodyText.includes(secret)) {
        domHits.push({ secret, url: domSnapshot.href, phase: "final" });
      }
    }

    return {
      recordedDomHits,
      domHits,
      apiHits: [...apiHits],
    };
  };

  return {
    collectHits,
    async assertNoLeaks(contextLabel?: string): Promise<void> {
      const { domHits, apiHits: collectedApiHits } = await collectHits();
      const prefix = contextLabel ? `[${contextLabel}] ` : "";
      expect(
        domHits,
        `${prefix}Secret data flashed in document text: ${JSON.stringify(domHits)}`,
      ).toEqual([]);
      expect(
        collectedApiHits,
        `${prefix}Secret data leaked in 2xx JSON API response: ${JSON.stringify(collectedApiHits)}`,
      ).toEqual([]);
    },
    async expectHit(secret: string, contextLabel?: string): Promise<void> {
      const { recordedDomHits, apiHits: collectedApiHits } = await collectHits();
      const prefix = contextLabel ? `[${contextLabel}] ` : "";
      const matchingDomHits = recordedDomHits.filter((hit) => hit.secret === secret);
      const matchingApiHits = collectedApiHits.filter((hit) => hit.secret === secret);
      expect(
        matchingDomHits.length,
        `${prefix}Expected leak guard init script to record a DOM hit for ${JSON.stringify(secret)}, recorded: ${JSON.stringify(recordedDomHits)}`,
      ).toBeGreaterThan(0);
      expect(
        matchingApiHits.length,
        `${prefix}Expected leak guard response listener (${apiOrigin}) to record a 2xx JSON API hit for ${JSON.stringify(secret)}, recorded: ${JSON.stringify(collectedApiHits)}`,
      ).toBeGreaterThan(0);
    },
    dispose(): void {
      disposed = true;
      page.off("response", onResponse);
    },
  };
}
