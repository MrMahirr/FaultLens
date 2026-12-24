import { describe, expect, it } from "vitest";
import { LOCALES } from "@/i18n/config";
import { MESSAGES } from "@/messages";

const QUOTED_LABEL_RE = /\u201C([^\u201C\u201D]+)\u201D/g;
const RICH_TEXT_TAG_RE = /<\/?[a-zA-Z][\w-]*>/g;

/** Walks a message subtree and returns each leaf string with its dotted path. */
function collectEntries(node: unknown, prefix = ""): Array<{ path: string; value: string }> {
  if (typeof node === "string") {
    return [{ path: prefix, value: node }];
  }
  if (!node || typeof node !== "object") {
    return [];
  }
  return Object.entries(node).flatMap(([key, value]) =>
    collectEntries(value, prefix ? `${prefix}.${key}` : key),
  );
}

/**
 * Collects every UI string from a locale's non-help message namespaces.
 * Strips rich-text tags (e.g. `<m>...</m>`) and allows an optional trailing colon so labels like
 * `“Koşul:”` / `“Condition:”` match consistently.
 */
function collectUiLabels(messages: object): Set<string> {
  const labels = new Set<string>();
  for (const [namespace, tree] of Object.entries(messages)) {
    if (namespace === "help") continue;
    for (const { value } of collectEntries(tree)) {
      const plain = value.replace(RICH_TEXT_TAG_RE, "").trim();
      labels.add(value);
      labels.add(plain);
      if (plain.endsWith(":")) {
        labels.add(plain.slice(0, -1));
      }
    }
  }
  return labels;
}

function extractQuotedLabels(text: string): string[] {
  return Array.from(text.matchAll(QUOTED_LABEL_RE), (match) => match[1]);
}

function hasBalancedQuotes(text: string): boolean {
  let open = false;
  for (const char of text) {
    if (char === "\u201C") {
      if (open) return false;
      open = true;
    } else if (char === "\u201D") {
      if (!open) return false;
      open = false;
    }
  }
  return !open;
}

/** Finds every `“...”` label in a help topics tree that does not match a known UI label. */
function findUnknownLabels(
  topics: object,
  knownLabels: ReadonlySet<string>,
): Array<{ path: string; label: string }> {
  const unknown: Array<{ path: string; label: string }> = [];
  for (const { path, value } of collectEntries(topics)) {
    for (const label of extractQuotedLabels(value)) {
      const withoutColon = label.endsWith(":") ? label.slice(0, -1) : label;
      if (!knownLabels.has(label) && !knownLabels.has(withoutColon)) {
        unknown.push({ path, label });
      }
    }
  }
  return unknown;
}

describe("help topic UI labels", () => {
  it("matches every quoted UI label in help.topics to another message file in each locale", () => {
    for (const locale of LOCALES) {
      const topics = MESSAGES[locale].help.topics;
      for (const { path, value } of collectEntries(topics)) {
        expect(hasBalancedQuotes(value), `${locale}:${path} unbalanced quotes`).toBe(true);
      }

      const knownLabels = collectUiLabels(MESSAGES[locale]);
      expect(findUnknownLabels(topics, knownLabels), locale).toEqual([]);
    }
  });

  it("allows trailing colons and rich-text tags in catalog strings", () => {
    const known = collectUiLabels({
      alarms: { preview: "Koşul:", submit: "<b>Kuralı ekle</b>", host: "Host" },
    });
    expect(
      findUnknownLabels(
        {
          sample: {
            body: "“Koşul:” ve “Koşul” ile “Host:” ve “Kuralı ekle” etiketlerini kontrol edin.",
          },
        },
        known,
      ),
    ).toEqual([]);
  });

  it("fails for an invented label or one that only appears inside help.json", () => {
    expect(
      findUnknownLabels(
        { fake: { body: "“Hayali düğme” düğmesine tıklayın." } },
        collectUiLabels(MESSAGES.tr),
      ),
    ).toEqual([{ path: "fake.body", label: "Hayali düğme" }]);

    expect(
      findUnknownLabels(
        { fake: { body: "Click “Invented button”." } },
        collectUiLabels(MESSAGES.en),
      ),
    ).toEqual([{ path: "fake.body", label: "Invented button" }]);

    const helpOnlyTitle = MESSAGES.tr.help.topics["alarm-rule"].title;
    expect(
      findUnknownLabels(
        { fake: { body: `“${helpOnlyTitle}” konusunu açın.` } },
        collectUiLabels(MESSAGES.tr),
      ),
    ).toEqual([{ path: "fake.body", label: helpOnlyTitle }]);
  });
});
