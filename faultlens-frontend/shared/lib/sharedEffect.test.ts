import { describe, expect, it, vi } from "vitest";
import { sharedEffect } from "./sharedEffect";

describe("sharedEffect", () => {
  it("applies once for any number of holders and undoes after the last release", () => {
    const undo = vi.fn();
    const apply = vi.fn(() => undo);
    const hold = sharedEffect(apply);

    const first = hold();
    const second = hold();
    expect(apply).toHaveBeenCalledOnce();

    first();
    first();
    expect(undo).not.toHaveBeenCalled();

    second();
    expect(undo).toHaveBeenCalledOnce();

    hold()();
    expect(apply).toHaveBeenCalledTimes(2);
    expect(undo).toHaveBeenCalledTimes(2);
  });
});
