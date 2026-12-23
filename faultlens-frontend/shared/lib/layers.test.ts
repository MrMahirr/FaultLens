import { describe, expect, it } from "vitest";
import { isTopLayer, pushLayer, removeLayer, type LayerToken } from "./layers";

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
});
