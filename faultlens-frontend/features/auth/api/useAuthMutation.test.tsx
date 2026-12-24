import { http, HttpResponse } from "msw";
import { beforeEach, describe, expect, it } from "vitest";
import { act, renderHook, waitFor } from "@/test/rtl";
import { API, ok, server } from "@/test/msw/server";
import { createTestQueryClient, fakeToken, queryWrapper } from "@/test/utils";
import { useAuthStore } from "@/features/auth/store/auth.store";
import { profileKeys } from "./useProfile";
import { useChangePasswordMutation } from "./useAuthMutation";

describe("useChangePasswordMutation", () => {
  beforeEach(() => {
    useAuthStore.setState({ token: "old", user: { username: "ayse", role: "VIEWER" } });
  });

  it("swaps in the fresh token and invalidates the cached profile", async () => {
    server.use(
      http.put(`${API}/auth/password`, () =>
        HttpResponse.json(
          ok({
            token: fakeToken("ayse", "VIEWER"),
            expires_at: "2026-12-16T00:00:00Z",
            must_change_password: false,
          }),
        ),
      ),
    );
    const client = createTestQueryClient();
    client.setQueryData(profileKeys.detail("ayse"), { username: "ayse" });
    const { result } = renderHook(() => useChangePasswordMutation(), {
      wrapper: queryWrapper(client),
    });

    await act(async () => {
      await result.current.mutateAsync({
        currentPassword: "Old-pass-1!",
        newPassword: "New-pass-1!",
      });
    });

    expect(useAuthStore.getState().token).not.toBe("old");
    await waitFor(() =>
      expect(client.getQueryState(profileKeys.detail("ayse"))?.isInvalidated).toBe(true),
    );
  });
});
