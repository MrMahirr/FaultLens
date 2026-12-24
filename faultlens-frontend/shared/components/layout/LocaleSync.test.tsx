import { http, HttpResponse } from "msw";
import { beforeEach, describe, expect, it, vi } from "vitest";
import userEvent from "@testing-library/user-event";
import { act, screen, waitFor } from "@/test/rtl";
import type { Locale } from "@/i18n/config";
import { resetProfileLocaleClaims, useChangeLocale } from "@/shared/lib/locale";
import { API, ok, server } from "@/test/msw/server";
import { useAuthStore } from "@/features/auth/store/auth.store";
import { renderWithQuery, signInAs } from "@/test/utils";
import { profileHandler } from "@/features/settings/components/accountTestUtils";
import { LocaleSync } from "./LocaleSync";

const refresh = vi.fn();
vi.mock("next/navigation", () => ({
  useRouter: () => ({ refresh, push: vi.fn(), replace: vi.fn() }),
}));

function useServer(profileLocale: string | null, defaultLanguage = "tr") {
  server.use(
    http.get(`${API}/settings/language`, () =>
      HttpResponse.json(ok({ language: defaultLanguage })),
    ),
    profileHandler({ locale: profileLocale }),
  );
}

/** A language pick the way the menu makes it (explicit, so it is remembered on this device). */
function Picker({ to }: { to: Locale }) {
  const { change } = useChangeLocale();
  return (
    <button type="button" onClick={() => change(to)}>
      pick {to}
    </button>
  );
}

describe("LocaleSync", () => {
  beforeEach(() => {
    refresh.mockClear();
    document.cookie = "NEXT_LOCALE=; max-age=0; path=/";
    document.documentElement.lang = "tr";
    localStorage.clear();
    resetProfileLocaleClaims();
    signInAs("VIEWER", "ayse");
  });

  it("applies the stored profile language once after sign-in", async () => {
    useServer("en");
    const { rerender } = renderWithQuery(<LocaleSync />);

    await waitFor(() => expect(document.documentElement.lang).toBe("en"));
    expect(refresh).toHaveBeenCalledTimes(1);

    // Re-rendering must not apply it again (no loop, later menu picks are not undone).
    rerender(<LocaleSync />);
    await new Promise((resolve) => setTimeout(resolve, 50));
    expect(refresh).toHaveBeenCalledTimes(1);
  });

  it("applies the stored profile language once per user across remounts (one shell per layout)", async () => {
    useServer("en");
    const first = renderWithQuery(<LocaleSync />);
    await waitFor(() => expect(document.documentElement.lang).toBe("en"));
    first.unmount();

    // Navigating to another layout mounts a fresh shell; the profile is cached, the language is not re-applied.
    document.documentElement.lang = "tr";
    refresh.mockClear();
    renderWithQuery(<LocaleSync />, first.client);
    await new Promise((resolve) => setTimeout(resolve, 100));

    expect(refresh).not.toHaveBeenCalled();
    expect(document.documentElement.lang).toBe("tr");
  });

  it("does nothing when the profile language already matches the UI", async () => {
    useServer("tr", "en");
    renderWithQuery(<LocaleSync />);

    await new Promise((resolve) => setTimeout(resolve, 100));
    // Neither the profile (tr == UI) nor the instance default (en) changes the language.
    expect(refresh).not.toHaveBeenCalled();
    expect(document.documentElement.lang).toBe("tr");
  });

  it("uses the instance default for a user who never chose a language (profile locale null)", async () => {
    useServer(null, "en");
    renderWithQuery(<LocaleSync />);

    await waitFor(() => expect(document.documentElement.lang).toBe("en"));
    // Not an explicit choice: the user's first real pick still replaces it.
    expect(localStorage.getItem("fl-locale-explicit")).toBeNull();
  });

  it("keeps a language the user picked afterwards instead of re-applying the stored one", async () => {
    useServer("en");
    const { client } = renderWithQuery(
      <>
        <LocaleSync />
        <Picker to="tr" />
      </>,
    );
    await waitFor(() => expect(document.documentElement.lang).toBe("en"));

    await userEvent.click(screen.getByRole("button", { name: "pick tr" }));
    expect(document.documentElement.lang).toBe("tr");
    refresh.mockClear();

    // The profile query refetching (window focus, invalidation) must not undo the pick.
    await act(async () => {
      await client.invalidateQueries();
    });
    await new Promise((resolve) => setTimeout(resolve, 50));
    expect(document.documentElement.lang).toBe("tr");
    expect(refresh).not.toHaveBeenCalled();
  });

  it("does not let the instance default override a language the user picked", async () => {
    useServer(null, "en");
    renderWithQuery(
      <>
        <LocaleSync />
        <Picker to="tr" />
      </>,
    );
    await waitFor(() => expect(document.documentElement.lang).toBe("en"));

    await userEvent.click(screen.getByRole("button", { name: "pick tr" }));
    await new Promise((resolve) => setTimeout(resolve, 100));

    expect(document.documentElement.lang).toBe("tr");
    expect(localStorage.getItem("fl-locale-explicit")).toBe("1");
  });

  it("applies the profile language again after a soft sign-out and sign-in as the same user", async () => {
    useServer("en");
    const first = renderWithQuery(<LocaleSync />);
    await waitFor(() => expect(document.documentElement.lang).toBe("en"));
    first.unmount();

    // Session expiry / change-password logout: no reload, module state survives.
    act(() => useAuthStore.getState().logout());
    document.documentElement.lang = "tr";
    refresh.mockClear();
    signInAs("VIEWER", "ayse");
    renderWithQuery(<LocaleSync />);

    await waitFor(() => expect(document.documentElement.lang).toBe("en"));
    expect(refresh).toHaveBeenCalledTimes(1);
  });
});
