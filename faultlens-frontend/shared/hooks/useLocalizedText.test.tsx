import { describe, expect, it } from "vitest";
import { render, screen, IntlWrapper } from "@/test/rtl";
import { useLocalizedText } from "./useLocalizedText";

function Text({ english }: { english?: string | null }) {
  const localize = useLocalizedText();
  return <p>{localize("Bilinmeyen hata", english)}</p>;
}

describe("useLocalizedText", () => {
  it("shows the Turkish text in Turkish, whatever English there is", () => {
    render(<Text english="Unknown error" />);

    expect(screen.getByText("Bilinmeyen hata")).toBeInTheDocument();
  });

  it("shows the English text in English", () => {
    render(
      <IntlWrapper locale="en">
        <Text english="Unknown error" />
      </IntlWrapper>,
    );

    expect(screen.getByText("Unknown error")).toBeInTheDocument();
  });

  it.each([undefined, null, ""])("falls back to Turkish when the English is %j", (english) => {
    render(
      <IntlWrapper locale="en">
        <Text english={english} />
      </IntlWrapper>,
    );

    expect(screen.getByText("Bilinmeyen hata")).toBeInTheDocument();
  });
});
