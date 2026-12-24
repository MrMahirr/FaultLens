import { describe, expect, it, vi } from "vitest";
import {
  getTopLayerElement,
  hasOpenLayer,
  isTopLayer,
  pushLayer,
  removeLayer,
  subscribeLayers,
  trackNewLayers,
  type LayerToken,
} from "./layers";

describe("layers", () => {
  it("marks only the most recently pushed layer as topmost", () => {
    const first = pushLayer();
    expect(isTopLayer(first)).toBe(true);

    const second = pushLayer();
    expect(isTopLayer(first)).toBe(false);
    expect(isTopLayer(second)).toBe(true);

    removeLayer(second);
    expect(isTopLayer(second)).toBe(false);
    expect(isTopLayer(first)).toBe(true);

    removeLayer(first);
    expect(isTopLayer(first)).toBe(false);
  });

  it("keeps the topmost layer intact when an underlying layer is removed", () => {
    const bottom = pushLayer();
    const middle = pushLayer();
    const top = pushLayer();

    removeLayer(middle);
    expect(isTopLayer(top)).toBe(true);
    expect(isTopLayer(middle)).toBe(false);

    removeLayer(top);
    expect(isTopLayer(bottom)).toBe(true);

    removeLayer(bottom);
    expect(isTopLayer(bottom)).toBe(false);
  });

  it("ignores removing an unknown or already-removed token", () => {
    const unknown: LayerToken = Symbol("unknown");
    expect(isTopLayer(unknown)).toBe(false);
    expect(() => removeLayer(unknown)).not.toThrow();

    const active = pushLayer();
    removeLayer(unknown);
    expect(isTopLayer(active)).toBe(true);

    removeLayer(active);
    removeLayer(active);
    expect(isTopLayer(active)).toBe(false);
  });

  it("reports whether a layer opened since tracking started is still open", () => {
    const before = pushLayer();
    const hasNewLayer = trackNewLayers();
    expect(hasNewLayer()).toBe(false);

    const after = pushLayer();
    expect(hasNewLayer()).toBe(true);

    removeLayer(after);
    expect(hasNewLayer()).toBe(false);
    removeLayer(before);
  });

  it("notifies subscribers when the stack changes, until they unsubscribe", () => {
    const listener = vi.fn();
    const unsubscribe = subscribeLayers(listener);

    const token = pushLayer();
    removeLayer(token);
    removeLayer(token);
    expect(listener).toHaveBeenCalledTimes(2);

    unsubscribe();
    removeLayer(pushLayer());
    expect(listener).toHaveBeenCalledTimes(2);
  });

  it("reports open state and the topmost layer element", () => {
    expect(hasOpenLayer()).toBe(false);
    expect(getTopLayerElement()).toBeNull();

    const outerEl = document.createElement("div");
    const innerEl = document.createElement("div");
    const outer = pushLayer(outerEl);
    expect(hasOpenLayer()).toBe(true);
    expect(getTopLayerElement()).toBe(outerEl);

    const inner = pushLayer(innerEl);
    expect(getTopLayerElement()).toBe(innerEl);

    removeLayer(inner);
    expect(getTopLayerElement()).toBe(outerEl);

    removeLayer(outer);
    expect(hasOpenLayer()).toBe(false);
    expect(getTopLayerElement()).toBeNull();
  });
});
