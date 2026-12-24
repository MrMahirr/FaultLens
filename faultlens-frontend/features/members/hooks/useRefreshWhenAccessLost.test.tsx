import { renderHook } from "@testing-library/react";
import { describe, expect, it, vi } from "vitest";
import { createTestQueryClient, queryWrapper } from "@/test/utils";
import { useRefreshWhenAccessLost } from "./useRefreshWhenAccessLost";

function refusal(code: string) {
  return { response: { status: 403, data: { error: { code } } }, isAxiosError: true };
}

function setup(initial: { isSuccess: boolean; error: unknown }) {
  const client = createTestQueryClient();
  const invalidate = vi.spyOn(client, "invalidateQueries").mockResolvedValue();
  const view = renderHook((query) => useRefreshWhenAccessLost(query), {
    initialProps: initial,
    wrapper: queryWrapper(client),
  });
  return { invalidate, ...view };
}

describe("useRefreshWhenAccessLost", () => {
  it("reloads the workspaces when the list is refused as ACCESS_DENIED", () => {
    const { invalidate } = setup({ isSuccess: false, error: refusal("ACCESS_DENIED") });
    expect(invalidate).toHaveBeenCalledTimes(1);
    expect(invalidate).toHaveBeenCalledWith({ queryKey: ["workspaces"] });
  });

  it("does not for other refusals or while nothing failed", () => {
    expect(
      setup({ isSuccess: false, error: refusal("MEMBER_NOT_FOUND") }).invalidate,
    ).not.toHaveBeenCalled();
    expect(setup({ isSuccess: true, error: null }).invalidate).not.toHaveBeenCalled();
  });

  it("does not start a loop when the reload makes the list pending and it is refused again", () => {
    const { invalidate, rerender } = setup({ isSuccess: false, error: refusal("ACCESS_DENIED") });
    // The reload: the list has no data, so it goes back to pending (error cleared) ...
    rerender({ isSuccess: false, error: null });
    // ... and fails with the same refusal again.
    rerender({ isSuccess: false, error: refusal("ACCESS_DENIED") });
    rerender({ isSuccess: false, error: null });
    rerender({ isSuccess: false, error: refusal("ACCESS_DENIED") });

    expect(invalidate).toHaveBeenCalledTimes(1);
  });

  it("reloads again for a new failure after the list has worked in between", () => {
    const { invalidate, rerender } = setup({ isSuccess: false, error: refusal("ACCESS_DENIED") });
    rerender({ isSuccess: true, error: null });
    rerender({ isSuccess: false, error: refusal("WORKSPACE_NOT_FOUND") });

    expect(invalidate).toHaveBeenCalledTimes(2);
  });
});
