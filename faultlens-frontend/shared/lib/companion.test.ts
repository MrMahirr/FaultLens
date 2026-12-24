import { describe, expect, it, vi } from "vitest";
import { getCompanion, registerCompanion, subscribeCompanion } from "./companion";

describe("companion", () => {
  it("tracks the active companion element and notifies subscribers", () => {
    const listener = vi.fn();
    const unsubscribe = subscribeCompanion(listener);
    const panel = document.createElement("div");

    expect(getCompanion()).toBeNull();

    const unregister = registerCompanion(panel);
    expect(getCompanion()).toBe(panel);
    expect(listener).toHaveBeenCalledTimes(1);

    unregister();
    expect(getCompanion()).toBeNull();
    expect(listener).toHaveBeenCalledTimes(2);

    // Calling unregister twice is a no-op and does not notify again.
    unregister();
    expect(listener).toHaveBeenCalledTimes(2);

    unsubscribe();
    const unregisterAfter = registerCompanion(panel);
    unregisterAfter();
    expect(listener).toHaveBeenCalledTimes(2);
  });

  it("keeps the latest companion when two overlap and release out of order", () => {
    const first = document.createElement("div");
    const second = document.createElement("div");

    const releaseFirst = registerCompanion(first);
    const releaseSecond = registerCompanion(second);
    expect(getCompanion()).toBe(second);

    releaseFirst();
    expect(getCompanion()).toBe(second);

    releaseSecond();
    expect(getCompanion()).toBeNull();
  });
});
