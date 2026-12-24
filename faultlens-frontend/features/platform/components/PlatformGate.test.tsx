import { beforeEach, describe, expect, it } from "vitest";
import { render, screen } from "@/test/rtl";
import { signInAs } from "@/test/utils";
import { useAuthStore } from "@/features/auth/store/auth.store";
import { PlatformGate } from "./PlatformGate";

describe("PlatformGate", () => {
  beforeEach(() => signInAs("ADMIN", "alice"));

  it("shows its content to a platform administrator", () => {
    render(
      <PlatformGate>
        <p>installation settings</p>
      </PlatformGate>,
    );

    expect(screen.getByText("installation settings")).toBeInTheDocument();
  });

  it("waits for the session to be restored instead of refusing", () => {
    useAuthStore.setState({ token: null });
    render(
      <PlatformGate>
        <p>installation settings</p>
      </PlatformGate>,
    );

    expect(screen.queryByRole("heading", { level: 1 })).not.toBeInTheDocument();
    expect(screen.getByRole("status")).toHaveTextContent("Yükleniyor");
  });

  it.each(["EDITOR", "VIEWER"] as const)("refuses a global %s", (role) => {
    signInAs(role, "someone");
    render(
      <PlatformGate>
        <p>installation settings</p>
      </PlatformGate>,
    );

    expect(screen.queryByText("installation settings")).not.toBeInTheDocument();
    expect(screen.queryByRole("alert")).not.toBeInTheDocument();
    expect(screen.getByRole("heading", { level: 1 })).toHaveTextContent(
      "Yalnızca platform yöneticileri",
    );
    expect(screen.getByRole("link", { name: "Hesabıma dön" })).toHaveAttribute("href", "/account");
  });
});
