import type { BrowserContext } from "@playwright/test";

/** What the videos show as the API address. */
export const PUBLIC_API_ADDRESS = "https://faultlens.example.com";

/**
 * Shows an example address wherever the page prints the local API's. Only the text on screen
 * changes; requests still go to the local stack.
 */
export async function showPublicApiAddress(context: BrowserContext): Promise<void> {
  await context.addInitScript((publicAddress) => {
    const local = /https?:\/\/(localhost|127\.0\.0\.1)(:\d+)?/g;
    const rewrite = (node: Node) => {
      if (node.nodeType !== Node.TEXT_NODE) return node.childNodes.forEach(rewrite);
      const text = node.nodeValue ?? "";
      const shown = text.replace(local, publicAddress);
      if (shown !== text) node.nodeValue = shown;
    };
    new MutationObserver((records) => {
      for (const record of records) {
        if (record.type === "characterData") rewrite(record.target);
        else record.addedNodes.forEach(rewrite);
      }
    }).observe(document, { subtree: true, childList: true, characterData: true });
  }, PUBLIC_API_ADDRESS);
}
