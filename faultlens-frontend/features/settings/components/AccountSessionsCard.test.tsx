import { screen, waitFor, within } from "@/test/rtl";
import userEvent from "@testing-library/user-event";
import { http, HttpResponse } from "msw";
import toast from "react-hot-toast";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { SESSION_COOKIE, useAuthStore } from "@/features/auth/store/auth.store";
import { navigateTo } from "@/shared/lib/navigation";
import { API, fail, server } from "@/test/msw/server";
import { renderWithQuery } from "@/test/utils";
import { AccountSessionsCard } from "./AccountSessionsCard";

vi.mock("@/shared/lib/navigation", () => ({ navigateTo: vi.fn() }));

describe("AccountSessionsCard", () => {
  beforeEach(() => {
    vi.mocked(navigateTo).mockClear();
    useAuthStore.setState({ token: "t", user: { username: "ayse", role: "VIEWER" } });
    document.cookie = `${SESSION_COOKIE}=9999999999; path=/`;
    vi.spyOn(toast, "error").mockImplementation(() => "");
  });

  it("never revokes on a single click: a confirm dialog explains this device signs out too", async () => {
    let called = 0;
    server.use(
      http.post(`${API}/auth/sessions/revoke-all`, () => {
        called += 1;
        return new HttpResponse(null, { status: 204 });
      }),
    );
    renderWithQuery(<AccountSessionsCard />);

    await userEvent.setup().click(screen.getByRole("button", { name: "Tüm oturumları kapat" }));

    const dialog = await screen.findByRole("alertdialog");
    expect(within(dialog).getByText(/Bu cihaz dahil tüm cihazlardan/)).toBeInTheDocument();
    expect(called).toBe(0);
  });

  it("revokes all sessions, clears the local session and goes to /login with a notice", async () => {
    let called = 0;
    server.use(
      http.post(`${API}/auth/sessions/revoke-all`, () => {
        called += 1;
        return new HttpResponse(null, { status: 204 });
      }),
    );
    const user = userEvent.setup();
    renderWithQuery(<AccountSessionsCard />);

    await user.click(screen.getByRole("button", { name: "Tüm oturumları kapat" }));
    const dialog = await screen.findByRole("alertdialog");
    await user.click(within(dialog).getByRole("button", { name: "Tüm oturumları kapat" }));

    await waitFor(() => expect(navigateTo).toHaveBeenCalledWith("/login?notice=sessions_revoked"));
    expect(called).toBe(1);
    expect(useAuthStore.getState().token).toBeNull();
    expect(useAuthStore.getState().user).toBeNull();
    expect(document.cookie).not.toContain(`${SESSION_COOKIE}=9999999999`);
  });

  it("keeps the session and reports a failure", async () => {
    server.use(
      http.post(`${API}/auth/sessions/revoke-all`, () =>
        HttpResponse.json(fail("INTERNAL_ERROR", "boom"), { status: 500 }),
      ),
    );
    const user = userEvent.setup();
    renderWithQuery(<AccountSessionsCard />);

    await user.click(screen.getByRole("button", { name: "Tüm oturumları kapat" }));
    const dialog = await screen.findByRole("alertdialog");
    await user.click(within(dialog).getByRole("button", { name: "Tüm oturumları kapat" }));

    await waitFor(() => expect(toast.error).toHaveBeenCalled());
    expect(navigateTo).not.toHaveBeenCalled();
    expect(useAuthStore.getState().token).toBe("t");
  });
});
