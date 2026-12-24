import { describe, expect, it, vi } from "vitest";
import {
  claimDockedPanel,
  closeDockedPanel,
  getDockedPanelServerSnapshot,
  getDockedPanelSnapshot,
  pushDockedTopicOverride,
  subscribeDockedPanel,
} from "./dockedPanel";

describe("dockedPanel", () => {
  it("tracks one docked slot, closes previous holders, and keeps stable snapshots", () => {
    const listener = vi.fn();
    const unsubscribe = subscribeDockedPanel(listener);

    const initial = getDockedPanelSnapshot();
    expect(initial).toBe(getDockedPanelServerSnapshot());
    expect(initial).toEqual({ owner: null, topicOverride: null, overrideOwner: null });

    const closeFirst = vi.fn();
    const releaseFirst = claimDockedPanel("first", closeFirst);
    const firstSnap = getDockedPanelSnapshot();
    expect(firstSnap).toEqual({ owner: "first", topicOverride: null, overrideOwner: null });
    expect(getDockedPanelSnapshot()).toBe(firstSnap);
    expect(listener).toHaveBeenCalledTimes(1);

    const closeSecond = vi.fn();
    const releaseSecond = claimDockedPanel("second", closeSecond);
    expect(closeFirst).toHaveBeenCalledOnce();
    expect(getDockedPanelSnapshot()).toEqual({
      owner: "second",
      topicOverride: null,
      overrideOwner: null,
    });
    expect(listener).toHaveBeenCalledTimes(2);

    // Releasing the replaced slot is a no-op and does not notify.
    releaseFirst();
    expect(getDockedPanelSnapshot().owner).toBe("second");
    expect(listener).toHaveBeenCalledTimes(2);

    closeDockedPanel();
    expect(closeSecond).toHaveBeenCalledOnce();

    releaseSecond();
    expect(getDockedPanelSnapshot()).toBe(initial);
    expect(listener).toHaveBeenCalledTimes(3);

    unsubscribe();
  });

  it("stacks topic overrides, updates in place, and skips notifications for hidden entries", () => {
    const listener = vi.fn();
    const unsubscribe = subscribeDockedPanel(listener);

    const outer = pushDockedTopicOverride("dialog-1", "source-choose");
    expect(getDockedPanelSnapshot()).toEqual({
      owner: null,
      topicOverride: "source-choose",
      overrideOwner: "dialog-1",
    });
    expect(listener).toHaveBeenCalledTimes(1);

    // Updating to the same topic does not allocate a new snapshot or notify.
    const beforeSame = getDockedPanelSnapshot();
    outer.update("source-choose");
    expect(getDockedPanelSnapshot()).toBe(beforeSame);
    expect(listener).toHaveBeenCalledTimes(1);

    // Updating the active override notifies and changes topic in place.
    outer.update("source-http");
    expect(getDockedPanelSnapshot()).toEqual({
      owner: null,
      topicOverride: "source-http",
      overrideOwner: "dialog-1",
    });
    expect(listener).toHaveBeenCalledTimes(2);

    // A nested dialog override takes precedence.
    const inner = pushDockedTopicOverride("dialog-2", "api-key");
    const innerSnap = getDockedPanelSnapshot();
    expect(innerSnap).toEqual({
      owner: null,
      topicOverride: "api-key",
      overrideOwner: "dialog-2",
    });
    expect(listener).toHaveBeenCalledTimes(3);

    // Updating the hidden outer override does not change the visible snapshot or notify.
    outer.update("source-ssh");
    expect(getDockedPanelSnapshot()).toBe(innerSnap);
    expect(listener).toHaveBeenCalledTimes(3);

    // Releasing the inner override reveals the updated outer override.
    inner.release();
    expect(getDockedPanelSnapshot()).toEqual({
      owner: null,
      topicOverride: "source-ssh",
      overrideOwner: "dialog-1",
    });
    expect(listener).toHaveBeenCalledTimes(4);

    // Double release is a no-op.
    inner.release();
    expect(listener).toHaveBeenCalledTimes(4);

    outer.release();
    expect(getDockedPanelSnapshot()).toEqual({
      owner: null,
      topicOverride: null,
      overrideOwner: null,
    });
    expect(listener).toHaveBeenCalledTimes(5);

    unsubscribe();
  });
});
