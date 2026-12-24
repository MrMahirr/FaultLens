import { render, screen, waitFor } from "@/test/rtl";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { useAuthStore } from "@/features/auth/store/auth.store";
import { fakeToken } from "@/test/utils";
import AuthLayout from "./layout";
import { savePendingInvite } from "@/features/auth/lib/pendingInvite";

const replace = vi.fn();
let pathname = "/login";
vi.mock("next/navigation", () => ({
  useRouter: () => ({ replace, push: vi.fn() }),
  usePathname: () => pathname,
}));
vi.mock("@/shared/components/layout/AuthShell", () => ({
  AuthShell: ({ children }: { children: React.ReactNode }) => <div>{children}</div>,
}));

function signIn(mustChangePassword = false) {
  useAuthStore.setState({
    token: fakeToken("ayse", "ADMIN"),
    user: { username: "ayse", role: "ADMIN", mustChangePassword },
  });
}

describe("AuthLayout", () => {
  beforeEach(() => {
    replace.mockReset();
    sessionStorage.clear();
    pathname = "/login";
    useAuthStore.setState({ token: null, user: null });
  });

  it("sends a signed-in visitor of /login to the dashboard", async () => {
    signIn();
    render(<AuthLayout>page</AuthLayout>);
    await waitFor(() => expect(replace).toHaveBeenCalledWith("/dashboard"));
  });

  it("sends a visitor who signed in for an invitation back to it, not to the dashboard", async () => {
    savePendingInvite("invite-secret");
    signIn();
    render(<AuthLayout>page</AuthLayout>);

    await waitFor(() => expect(replace).toHaveBeenCalledWith("/invite"));
    expect(replace).not.toHaveBeenCalledWith("/dashboard");
  });

  it("still asks for the new password first", async () => {
    savePendingInvite("invite-secret");
    signIn(true);
    render(<AuthLayout>page</AuthLayout>);
    await waitFor(() => expect(replace).toHaveBeenCalledWith("/change-password"));
  });

  it("lets a signed-in account stay on the invitation page", () => {
    pathname = "/invite";
    signIn();
    render(<AuthLayout>invitation page</AuthLayout>);

    expect(screen.getByText("invitation page")).toBeInTheDocument();
    expect(replace).not.toHaveBeenCalled();
  });
});
