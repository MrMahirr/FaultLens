import { afterEach, describe, expect, it } from "vitest";
import { lockScroll } from "./scrollLock";

describe("scrollLock", () => {
  afterEach(() => {
    document.body.style.overflow = "";
  });

  it("saves the previous value on the first lock and restores it on release", () => {
    document.body.style.overflow = "clip";

    const release = lockScroll();
    expect(document.body.style.overflow).toBe("hidden");

    release();
    expect(document.body.style.overflow).toBe("clip");
  });

  it("stays locked until the last lock is released, in any order", () => {
    const first = lockScroll();
    const second = lockScroll();

    first();
    expect(document.body.style.overflow).toBe("hidden");

    second();
    expect(document.body.style.overflow).toBe("");
  });

  it("ignores a repeated release", () => {
    const first = lockScroll();
    const second = lockScroll();

    first();
    first();
    expect(document.body.style.overflow).toBe("hidden");

    second();
    expect(document.body.style.overflow).toBe("");
  });
});
