/**
 * The token of an invitation link, kept for the length of one sign-in. The link carries it in the
 * `#fragment` (never sent to a server); the page removes it from the address bar at once, so it has
 * to be remembered somewhere to survive signing in (a password form, or a round trip to Google).
 *
 * sessionStorage and nothing else: it belongs to this tab, dies with it and is never sent anywhere.
 * It is removed after success or a final failure, on every sign-out (the store's `logout`), after
 * 30 minutes, and when the person says "not now". Only switching account keeps it, on purpose. It is never put in a query string, a log or a
 * query-cache key.
 */
const PENDING_INVITE_KEY = "faultlens:pending-invite";

/**
 * How long the token is kept: a sign-in takes minutes, not hours. After that the link has to be
 * opened again; an invitation left behind in a shared browser does not wait for the next person.
 */
export const INVITE_LIFETIME_MS = 30 * 60 * 1000;

/** Where a sign-in goes back to. A fixed path: it is never taken from the address. */
export const INVITE_PATH = "/invite";

interface StoredInvite {
  token: string;
  savedAt: number;
}

export function savePendingInvite(token: string): void {
  if (typeof window === "undefined") return;
  try {
    const stored: StoredInvite = { token, savedAt: Date.now() };
    window.sessionStorage.setItem(PENDING_INVITE_KEY, JSON.stringify(stored));
  } catch {
    // Storage disabled: the link still works for a person who is already signed in.
  }
}

export function readPendingInvite(): string | null {
  if (typeof window === "undefined") return null;
  try {
    const raw = window.sessionStorage.getItem(PENDING_INVITE_KEY);
    if (raw === null) return null;
    const stored = JSON.parse(raw) as Partial<StoredInvite>;
    const token = typeof stored.token === "string" ? stored.token.trim() : "";
    const fresh =
      typeof stored.savedAt === "number" && Date.now() - stored.savedAt <= INVITE_LIFETIME_MS;
    if (token && fresh) return token;
    clearPendingInvite();
    return null;
  } catch {
    clearPendingInvite();
    return null;
  }
}

export function clearPendingInvite(): void {
  if (typeof window === "undefined") return;
  try {
    window.sessionStorage.removeItem(PENDING_INVITE_KEY);
  } catch {
    // Ignore storage errors.
  }
}

/**
 * Where to go once somebody is signed in: back to the invitation when one waits for them, else
 * `fallback`. The target is the fixed {@link INVITE_PATH}, so no address can steer it elsewhere.
 */
export function afterSignInPath(fallback: string): string {
  return readPendingInvite() ? INVITE_PATH : fallback;
}
