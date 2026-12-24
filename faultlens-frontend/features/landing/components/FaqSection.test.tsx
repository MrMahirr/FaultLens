import { describe, expect, it } from "vitest";
import { render, screen } from "@/test/rtl";
import { FaqSection } from "./FaqSection";

const EXPECTED_QUESTIONS = [
  "Log nedir?",
  "Uygulamamın kodunu değiştirmem gerekir mi?",
  "Yapay zekâ kullanmak zorunda mıyım?",
  "Çözdüğüm hata geri gelirse ne olur?",
  "Ekibimle birlikte kullanabilir miyim?",
];

describe("FaqSection", () => {
  it("renders five questions in order with only the first open by default", () => {
    const { container } = render(<FaqSection />);

    expect(screen.getByRole("heading", { name: "Merak edilenler" })).toBeInTheDocument();

    const detailsList = Array.from(container.querySelectorAll("details"));
    expect(detailsList).toHaveLength(5);

    const summaries = detailsList.map((el) => el.querySelector("summary")?.textContent?.trim());
    expect(summaries).toEqual(EXPECTED_QUESTIONS);

    expect(detailsList[0]).toHaveAttribute("open");
    for (const item of detailsList.slice(1)) {
      expect(item).not.toHaveAttribute("open");
    }
  });
});
