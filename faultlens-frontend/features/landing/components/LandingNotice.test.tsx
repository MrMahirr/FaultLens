import { render, screen, waitFor } from "@/test/rtl";
import userEvent from "@testing-library/user-event";
import { describe, expect, it } from "vitest";
import { LandingNotice } from "./LandingNotice";

describe("LandingNotice", () => {
  it("confirms an account deletion, scrubs ?notice= and can be dismissed", async () => {
    window.history.replaceState(null, "", "/?notice=account_deleted");
    render(<LandingNotice />);

    expect(await screen.findByRole("status")).toHaveTextContent("Hesabınız silindi");
    await waitFor(() => expect(window.location.search).toBe(""));

    await userEvent.setup().click(screen.getByRole("button", { name: "Bildirimi kapat" }));
    expect(screen.queryByRole("status")).toBeNull();
  });

  it("renders nothing without the notice", () => {
    window.history.replaceState(null, "", "/");
    const { container } = render(<LandingNotice />);

    expect(container).toBeEmptyDOMElement();
  });
});
