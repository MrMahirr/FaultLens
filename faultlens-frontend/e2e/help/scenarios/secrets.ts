/** Stand-ins for the secrets a recording would otherwise show; the real ones never appear. */
import type { BrowserContext } from "@playwright/test";
import { answerChanged, type HelpMocks } from "../mocks";

/** Assembled from parts, so that no scanner takes it for a real key. */
export const SHOWN_API_KEY = ["flk", "example", "key", "not", "a", "real", "one"].join("_");

/** Shows the fake key instead of the one the backend has just created. */
export async function swapCreatedKey(mocks: HelpMocks): Promise<void> {
  await mocks.on("POST", /\/api\/v1\/api-keys$/, (route) =>
    answerChanged<{ token: string; key: { display_key: string } }>(route, (created) => {
      created.token = SHOWN_API_KEY;
      created.key.display_key = `${SHOWN_API_KEY.slice(0, 11)}_…`;
    }),
  );
  // The list shows the start of the key.
  await mocks.on("GET", /\/api\/v1\/api-keys$/, (route) =>
    answerChanged<Array<{ display_key: string }>>(route, (keys) => {
      for (const key of keys) key.display_key = `${SHOWN_API_KEY.slice(0, 11)}_…`;
    }),
  );
}

export const SHOWN_PASSWORD = ["Demo", "Pass", "2026!"].join("-");

/**
 * The temporary password is made in the browser, so no answer can carry a fake one: the text on
 * screen is replaced before it is painted.
 */
export async function showFakeTemporaryPassword(context: BrowserContext): Promise<void> {
  await context.addInitScript((shown) => {
    new MutationObserver(() => {
      const node = document.querySelector('[data-testid="temporary-password"]')?.firstChild;
      if (node && node.nodeValue !== shown) node.nodeValue = shown;
    }).observe(document, { subtree: true, childList: true, characterData: true });
  }, SHOWN_PASSWORD);
}
