import { render, screen } from "@/test/rtl";
import { describe, expect, it } from "vitest";
import { UserAttribution } from "./UserAttribution";

describe("UserAttribution", () => {
  it("shows an active username", () => {
    render(<UserAttribution username="ayse" className="font-medium" />);

    expect(screen.getByText("ayse")).toHaveClass("font-medium");
    expect(screen.queryByText("Silinmiş kullanıcı")).toBeNull();
  });

  it("shows a muted deleted-user label instead of any name", () => {
    render(<UserAttribution username={null} deleted />);

    const label = screen.getByText("Silinmiş kullanıcı");
    expect(label).toHaveClass("italic", "t3");
    expect(label).toHaveAttribute("data-deleted-user", "true");
  });

  it("prefers the deleted label even if a stale name is present", () => {
    render(<UserAttribution username="ghost" deleted />);

    expect(screen.getByText("Silinmiş kullanıcı")).toBeInTheDocument();
    expect(screen.queryByText("ghost")).toBeNull();
  });

  it("falls back for system actions", () => {
    render(<UserAttribution username={null} fallback="Sistem" />);

    expect(screen.getByText("Sistem")).toBeInTheDocument();
  });
});
