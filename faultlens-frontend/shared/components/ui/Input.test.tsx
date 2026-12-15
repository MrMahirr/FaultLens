import { describe, expect, it } from "vitest";
import { render, screen } from "@/test/rtl";
import { Input } from "./Input";

describe("Input", () => {
  it("describes itself with the hint alone, the error alone, or both", () => {
    const { rerender } = render(<Input label="Ad" hint="Adres: /x" />);
    expect(screen.getByLabelText("Ad")).toHaveAccessibleDescription("Adres: /x");

    rerender(<Input label="Ad" hint="Adres: /x" error="Çok kısa" />);
    expect(screen.getByLabelText("Ad")).toHaveAccessibleDescription("Çok kısa Adres: /x");

    rerender(<Input label="Ad" error="Çok kısa" />);
    expect(screen.getByLabelText("Ad")).toHaveAccessibleDescription("Çok kısa");
  });

  it("keeps a description the caller points at", () => {
    render(
      <>
        <p id="extra">Ek bilgi</p>
        <Input label="Ad" hint="Adres" aria-describedby="extra" />
      </>,
    );

    expect(screen.getByLabelText("Ad")).toHaveAccessibleDescription("Adres Ek bilgi");
  });
});
