import userEvent from "@testing-library/user-event";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { render, screen } from "@/test/rtl";
import { useAuthStore } from "@/features/auth/store/auth.store";
import { readPendingInvite, savePendingInvite } from "@/features/auth/lib/pendingInvite";
import { fakeToken } from "@/test/utils";
import ChangePasswordPage from "./page";

const replace = vi.fn();
vi.mock("next/navigation", () => ({
  useRouter: () => ({ replace, push: vi.fn() }),
  usePathname: () => "/change-password",
}));
vi.mock("@/shared/components/layout/AuthShell", () => ({
  AuthShell: ({ children }: { children: React.ReactNode }) => <div>{children}</div>,
}));
// The form itself is tested on its own; here only what the page does once the password is changed.
vi.mock("@/features/auth/components/ChangePasswordForm", () => ({
  ChangePasswordForm: ({ onSuccess }: { onSuccess: () => void }) => (
    <button
      type="button"
      onClick={() => {
        useAuthStore.getState().updateUser({ mustChangePassword: false });
        onSuccess();
      }}
    >
      changed
    </button>
  ),
}));

function signIn(mustChangePassword: boolean) {
  useAuthStore.setState({
    token: fakeToken("ayse", "ADMIN"),
    user: { username: "ayse", role: "ADMIN", mustChangePassword },
  });
}

describe("ChangePasswordPage", () => {
  beforeEach(() => {
    replace.mockReset();
    sessionStorage.clear();
    useAuthStore.setState({ token: null, user: null });
  });

  it("goes back to a waiting invitation when the password had to be changed to sign in", async () => {
    savePendingInvite("invite-secret");
    signIn(true);
    render(<ChangePasswordPage />);

    await userEvent.setup().click(await screen.findByRole("button", { name: "changed" }));

    expect(replace).toHaveBeenCalledWith("/invite");
    expect(readPendingInvite()).toBe("invite-secret");
  });

  it("does not drag a person who changes the password by choice into an old invitation", async () => {
    savePendingInvite("invite-secret");
    signIn(false);
    render(<ChangePasswordPage />);

    await userEvent.setup().click(await screen.findByRole("button", { name: "changed" }));

    expect(replace).toHaveBeenCalledWith("/dashboard");
  });
});
