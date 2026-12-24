import { describe, expect, it } from "vitest";
import { render, screen } from "@/test/rtl";
import { PageHeader } from "./PageHeader";

describe("PageHeader", () => {
  it("renders the help node beside the heading, not inside it", () => {
    render(<PageHeader title="Alarms" help={<button type="button">Help</button>} />);

    const heading = screen.getByRole("heading", { level: 1 });
    const help = screen.getByRole("button", { name: "Help" });
    expect(heading).toHaveTextContent(/^Alarms$/);
    expect(heading).not.toContainElement(help);
    expect(heading.parentElement).toContainElement(help);
  });

  it("lets a long heading wrap instead of pushing the help node out", () => {
    render(<PageHeader title="Alarms" help={<button type="button">Help</button>} />);

    expect(screen.getByRole("heading", { level: 1 })).toHaveClass("min-w-0", "break-words");
  });
});
