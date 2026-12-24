/** Lowercase without diacritics, Turkish dotless i included: "Işık" matches "isik". */
export function normalizeForSearch(value: string): string {
  return value
    .replaceAll("ı", "i")
    .replaceAll("İ", "i")
    .normalize("NFD")
    .replace(/\p{M}+/gu, "")
    .toLowerCase();
}

/** Whether every word of `query` occurs in `haystack` (both compared normalized). */
export function matchesQuery(haystack: string, query: string): boolean {
  const words = normalizeForSearch(query).split(/\s+/).filter(Boolean);
  if (words.length === 0) return true;
  const text = normalizeForSearch(haystack);
  return words.every((word) => text.includes(word));
}
