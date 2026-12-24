import { render, screen, waitFor } from "@/test/rtl";
import { describe, expect, it } from "vitest";
import { LoginNotice } from "./LoginNotice";

describe("LoginNotice", () => {
  it("announces revoked sessions once and scrubs ?notice= from the address", async () => {
    window.history.replaceState(null, "", "/login?notice=sessions_revoked&next=%2Fx");
    render(<LoginNotice />);

    expect(await screen.findByRole("status")).toHaveTextContent(
      "Tüm cihazlardaki oturumlarınız kapatıldı",
    );
    await waitFor(() => expect(window.location.search).toBe("?next=%2Fx"));
  });

  it("renders nothing for an unknown or missing notice", () => {
    window.history.replaceState(null, "", "/login?notice=whatever");
    const { container } = render(<LoginNotice />);

    expect(container).toBeEmptyDOMElement();
  });
});
