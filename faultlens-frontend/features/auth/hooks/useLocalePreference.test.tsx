import { http, HttpResponse } from "msw";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { act, renderHook, waitFor } from "@/test/rtl";
import { API, ok, server } from "@/test/msw/server";
import { queryWrapper, signInAs } from "@/test/utils";
import { profileHandler } from "@/features/settings/components/accountTestUtils";
import { useProfileQuery } from "@/features/auth/api/useProfile";
import { useLocalePreference } from "./useLocalePreference";

vi.mock("next/navigation", () => ({
  useRouter: () => ({ refresh: vi.fn(), push: vi.fn(), replace: vi.fn() }),
}));

describe("useLocalePreference", () => {
  beforeEach(() => {
    localStorage.clear();
    signInAs("VIEWER", "ayse");
  });

  function setup(profileLocale: string | null) {
    const bodies: unknown[] = [];
    server.use(
      profileHandler({ locale: profileLocale }),
      http.put(`${API}/auth/profile`, async ({ request }) => {
        bodies.push(await request.json());
        return HttpResponse.json(ok({}));
      }),
    );
    return bodies;
  }

  it("saves the language on screen when the profile locale was never chosen (null)", async () => {
    const bodies = setup(null);
    const { result } = renderHook(
      () => ({ pref: useLocalePreference(), profile: useProfileQuery() }),
      { wrapper: queryWrapper() },
    );
    // The UI language in tests is tr; wait for the profile to load.
    await waitFor(() => expect(result.current.profile.isSuccess).toBe(true));

    await act(async () => {
      await result.current.pref.select("tr");
    });
    await waitFor(() => expect(bodies).toEqual([{ locale: "tr" }]));
  });

  it("does nothing when the profile locale already equals the language on screen", async () => {
    const bodies = setup("tr");
    const { result } = renderHook(
      () => ({ pref: useLocalePreference(), profile: useProfileQuery() }),
      { wrapper: queryWrapper() },
    );
    await waitFor(() => expect(result.current.profile.isSuccess).toBe(true));

    await act(async () => {
      await result.current.pref.select("tr");
    });
    expect(bodies).toEqual([]);
  });
});
