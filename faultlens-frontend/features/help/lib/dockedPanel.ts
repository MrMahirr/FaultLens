import type { HelpTopicId } from "../types/help.types";

/**
 * Coordinates the single open non-modal (docked) help panel and the stack of topic overrides
 * registered by HelpButtons mounted inside open dialogs.
 */

export interface DockedPanelSnapshot {
  /** Owner id of the currently open docked panel, or `null` when none is open. */
  readonly owner: string | null;
  /** Topic of the topmost dialog HelpButton override, or `null` when none is active. */
  readonly topicOverride: HelpTopicId | null;
  /** Owner id of the topmost dialog HelpButton override, or `null` when none is active. */
  readonly overrideOwner: string | null;
}

export interface DockedTopicOverride {
  update: (topic: HelpTopicId) => void;
  release: () => void;
}

interface OverrideEntry {
  owner: string;
  topic: HelpTopicId;
}

const EMPTY_SNAPSHOT: DockedPanelSnapshot = Object.freeze({
  owner: null,
  topicOverride: null,
  overrideOwner: null,
});

let activeOwner: string | null = null;
let activeClose: (() => void) | null = null;
const overrides: OverrideEntry[] = [];
const listeners = new Set<() => void>();
let snapshot: DockedPanelSnapshot = EMPTY_SNAPSHOT;

function syncSnapshot(): void {
  const top = overrides[overrides.length - 1];
  const nextOwner = activeOwner;
  const nextTopic = top ? top.topic : null;
  const nextOverrideOwner = top ? top.owner : null;

  if (
    snapshot.owner === nextOwner &&
    snapshot.topicOverride === nextTopic &&
    snapshot.overrideOwner === nextOverrideOwner
  ) {
    return;
  }

  snapshot =
    nextOwner === null && nextTopic === null && nextOverrideOwner === null
      ? EMPTY_SNAPSHOT
      : Object.freeze({
          owner: nextOwner,
          topicOverride: nextTopic,
          overrideOwner: nextOverrideOwner,
        });

  for (const listener of listeners) {
    listener();
  }
}

/**
 * Claims the single docked-panel slot for `owner`, closing any previous holder.
 * Releasing only clears the slot if still held by the same registration.
 */
export function claimDockedPanel(owner: string, close: () => void): () => void {
  const previous = activeClose;
  activeOwner = owner;
  activeClose = close;
  if (previous && previous !== close) {
    previous();
  }
  syncSnapshot();

  return () => {
    if (activeClose === close) {
      activeOwner = null;
      activeClose = null;
      syncSnapshot();
    }
  };
}

/** Closes the currently open docked panel, if any. */
export function closeDockedPanel(): void {
  activeClose?.();
}

/**
 * Pushes a dialog topic override onto the stack. The last pushed entry wins until released;
 * `update` changes its topic in place without changing stack order.
 */
export function pushDockedTopicOverride(owner: string, topic: HelpTopicId): DockedTopicOverride {
  const entry: OverrideEntry = { owner, topic };
  overrides.push(entry);
  syncSnapshot();

  let released = false;
  return {
    update(nextTopic: HelpTopicId) {
      if (released || entry.topic === nextTopic) return;
      entry.topic = nextTopic;
      syncSnapshot();
    },
    release() {
      if (released) return;
      released = true;
      const index = overrides.indexOf(entry);
      if (index !== -1) {
        overrides.splice(index, 1);
        syncSnapshot();
      }
    },
  };
}

/** Calls `listener` when the visible docked-panel snapshot changes; returns the unsubscribe. */
export function subscribeDockedPanel(listener: () => void): () => void {
  listeners.add(listener);
  return () => {
    listeners.delete(listener);
  };
}

/** Stable snapshot for `useSyncExternalStore`. */
export function getDockedPanelSnapshot(): DockedPanelSnapshot {
  return snapshot;
}

/** Server snapshot for `useSyncExternalStore`. */
export function getDockedPanelServerSnapshot(): DockedPanelSnapshot {
  return EMPTY_SNAPSHOT;
}
